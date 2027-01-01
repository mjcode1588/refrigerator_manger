# 04. REST API 명세 (API Specification)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-22  
> **관련 문서**: [DB ERD](./03-database-erd.md), [인증 및 가구 공유](../03-features/01-auth-and-household.md), [보관 장소 및 재고](../03-features/02-storage-and-inventory.md), [장보기 리스트](../03-features/04-shopping-list.md)

---

## 1. 공통 규격

- **Base URL**: `https://<your-oci-domain>/api/v1`
- **인증 헤더**: `Authorization: Bearer <access_token>` (로그인/토큰 갱신/헬스체크 제외 필수)
- **인증 공통 오류** (인증이 필요한 모든 경로, `server/src/auth.rs`): 토큰 없음 `401 UNAUTHORIZED`, 만료 `401 TOKEN_EXPIRED`, 서명·형식 오류 `401 INVALID_TOKEN`, 토큰은 유효하지만 사용자가 없음 `401 USER_NOT_FOUND`
- **동시 요청 상한 (Phase 129)**: 서버가 동시에 처리 중인 API 요청이 `SERVER_MAX_CONCURRENT_REQUESTS`(기본 64, `0`이면 끔)개면 새 요청은 기다리지 않고 `503 SERVER_BUSY`(표준 오류 본문, "지금 요청이 많아 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.")로 거절합니다. `/health`는 상한에서 제외합니다.
- **느린 요청 제한 (Phase 168)**: JSON 본문 전체를 10초 안에 받지 못하면 `408 REQUEST_TIMEOUT`입니다. `/auth/register`·`/auth/login`·`/auth/dev-login`·`/auth/refresh`는 위 상한 안에서 따로 16개까지만 함께 처리하고(넘으면 `503 SERVER_BUSY`) 본문은 16KB까지입니다.
- **생성 요청 중복 방지 키 (Phase 137)**: 아래 생성 경로는 `Idempotency-Key` 요청 헤더를 받습니다(없으면 지금과 똑같이 동작). 자세한 규칙은 아래 `생성 요청 중복 방지 키` 절.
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
      "elapsed_ms": 75210
    }
  }
}
```
> 위 예시는 제공자 호출이 시간 초과된 동기 AI 오류입니다. Phase 119부터 동기 AI 오류 `details`에는 `stage`·`elapsed_ms`만 남습니다(`hint`·`error_type`·`model`은 서버 로그에만, `server/src/routes/menu_recommendations.rs` `client_facing_ai_error`). 작업 제한 시간(`AI_MENU_JOB_DEADLINE_SECONDS`)을 넘긴 `504 AI_TIMEOUT`은 `details`가 빈 객체(`{}`)입니다.

### 생성 요청 중복 방지 키 (`Idempotency-Key`, Phase 137)
서버는 저장했는데 응답만 늦게 와 앱이 시간 초과 뒤 다시 보내면 같은 것이 두 번 만들어졌습니다. 아래 `POST` 경로에 `Idempotency-Key` 헤더를 보내면 같은 요청을 한 번만 처리합니다(`server/src/idempotency.rs`).

- **대상 경로**: `POST /households/{household_id}/items`(품목 등록), `POST .../items/{item_id}/lots`(묶음 추가), `POST .../items/{item_id}/lots/{lot_id}/open`(묶음 일부 개봉), `POST /households/{household_id}/shopping-items`(장보기 추가), `POST /households/{household_id}/locations`(장소 추가), `POST /households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/cooked`(요리했어요 기록, Phase 145), `POST .../items/{item_id}/restore`(되돌리기, Phase 154). 다른 경로·메서드는 헤더를 무시합니다.
- **키 형식**: `[A-Za-z0-9_-]` 1~128자(앱은 제출 단위 UUID). 그 밖이면 `422` 검증 오류(`loc` = `["header", "Idempotency-Key"]`, `type` = `string_pattern_mismatch`). 인증 토큰이 없거나 잘못되면 키를 보지 않고 지금처럼 `401`.
- **범위**: (사용자, `POST` + 경로 틀, 키). 같은 키라도 다른 사용자·다른 대상 경로면 따로 셉니다. 요청 지문은 실제 경로·쿼리와 원본 본문의 SHA-256입니다.
- **처음 요청**: 처리 중 표시를 먼저 저장하고 실행합니다. 성공(2xx)이면 상태 코드·`Content-Type`·본문(256KB까지)을 저장하고, 실패(2xx 아님, 예: `422` 검증 오류·`404`)면 저장하지 않아 고친 요청을 같은 키로 다시 보낼 수 있습니다.
- **다시 온 같은 요청**: 저장한 상태 코드·본문·`Content-Type`을 그대로 돌려주고 응답 헤더 `Idempotent-Replayed: true`를 붙입니다(새로 만들지 않음).
- **처음 요청이 아직 처리 중**: `409 IDEMPOTENCY_IN_PROGRESS`("같은 요청을 아직 처리하고 있어요. 잠시 후 다시 확인해 주세요."). 처리 중 표시가 5분 넘게 남으면(서버 비정상 종료) 다시 실행합니다.
- **같은 키에 다른 요청**(경로·본문이 다름): `422 IDEMPOTENCY_KEY_REUSED`("같은 중복 방지 키로 다른 요청을 보냈어요. 새 요청에는 새 키를 써 주세요.").
- **보존**: `IDEMPOTENCY_KEY_RETENTION_HOURS`(기본 24시간)가 지난 키는 새 요청으로 보고, 주기 정리 작업이 500행씩 지웁니다.
- **알려진 틈**: 핸들러가 커밋한 뒤 응답을 저장하기 전에 서버가 죽으면, 5분 뒤 같은 키 재시도는 다시 실행됩니다. 연결이 끊겨도 처리·응답 저장은 서버에서 끝까지 돕니다.
- 동시 요청 상한(`503 SERVER_BUSY`)은 이 처리보다 먼저 적용됩니다.

### 입력 검증 규칙 (`422`, Phase 50)
요청 본문·쿼리 값이 규칙에 맞지 않으면 위 형식 대신 아래 검증 오류 형식으로 `422 Unprocessable Entity`를 반환합니다(`detail[].loc`이 문제 위치).
```json
{ "detail": [ { "type": "less_than_equal", "loc": ["body", "quantity"], "msg": "Input should be less than or equal to 99999999.99" } ] }
```

| 대상 | 규칙 | 위반 시 `type` |
|---|---|---|
| 수량 `quantity` — 품목 생성·수정, 장보기 생성·수정, 묶음 추가·수정, 품목 생성 `lots[].quantity`, AI 추천 부족 재료 장보기 추가 `items[].quantity`(Phase 109, 생략 시 `1.00`) | 소수 둘째 자리 반올림(ROUND_HALF_EVEN) 후 `> 0` 이고 `<= 99,999,999.99`(`NUMERIC(10,2)`). 저장 값은 반올림한 값(예: `1.234` → `1.23`, `0.004` → 거절) | `greater_than` / `less_than_equal` |
| 소비 `amount` — 품목 소비(`lot_id` 지정 포함)·묶음 소비, 개봉 분할 `quantity` — 묶음 개봉 (Phase 54) | 위 수량과 같은 기준(반올림 후 `> 0`, `<= 99,999,999.99`). 반올림한 값으로 소비·분할(예: `0.004` → 거절, `0.505` → `0.50`) | `greater_than` / `less_than_equal` |
| 묶음 합계 | 품목의 ACTIVE 묶음 수량 합계도 `<= 99,999,999.99`. 품목 생성 `lots[]` 합계(`loc: ["body", "lots"]`), 묶음 추가·수정 후 합계(`loc: ["body", "quantity"]`) | `less_than_equal` |
| 정렬 순서 `sort_order` — 보관 장소·카테고리 생성·수정 | `0 <= sort_order <= 2147483647`(`INTEGER`). 카테고리 생성에서 생략 시 자동 부여 값(최댓값 + 1)도 이 범위로 맞춤 | `greater_than_equal` / `less_than_equal` |
| 모든 문자열 — 본문(배열·객체 키 포함)·쿼리 값 (Phase 91) | NUL 문자(`\u0000`, 쿼리 `%00`) 거절. PostgreSQL `text`가 저장하지 못해 `500`이 나던 문제(SQLite는 그대로 저장) 방지. `msg`: `String should match pattern '^[^\\x00]*$'` | `string_pattern_mismatch` |
| 품목 검색어 `q` (`GET /items`) | 최대 100자(넘으면 자르지 않고 거절, `loc: ["query", "q"]`). `%`·`_`·`\`는 와일드카드가 아닌 글자 그대로 찾음(이름·메모 부분 일치, 대소문자 무시). Phase 109: 아래 텍스트 정규화를 거친 값으로 길이 검사·검색(`category` 쿼리도 같음) | `string_too_long` |
| 텍스트 정규화 — 사용자가 입력하는 문자열 전부(품목·장보기·보관 장소·카테고리·가구 이름, 단위, 카테고리 코드, 메모, 별명, 지역·마트(구버전 앱용 `location-settings` — 검사만 하고 저장하지 않음), 의견 제목·본문, AI 메뉴 요청 문자열, 부족 재료 이름·단위·메모, 진단 기록) (Phase 109) | 보이지 않는 형식 문자(U+200B~U+200F 폭 없는 공백·결합자·방향 표시, U+202A~U+202E·U+2066~U+2069 방향 제어, U+2060~U+2064, U+206A~U+206F, U+FEFF BOM, U+00AD, U+180E)를 지우고 NFC로 맞춘 뒤 앞뒤 공백 제거. 길이 제한·중복 검사·검색은 정규화한 값을 보고, 정규화한 값을 저장(이미 저장된 행은 바꾸지 않음). 형식 문자만 있는 이름은 빈 값 | `string_too_short`(필수 필드가 비면) |
| 제어 문자 — 한 줄 필드(품목·장보기·보관 장소·카테고리·가구 이름, 단위, 카테고리 코드, 아이콘, 별명, 지역·마트(구버전 앱용 `location-settings`), 의견 제목, AI 메뉴 `exclude_ingredients`(`region_override`는 Phase 262부터 읽지 않아 검사하지 않음), 부족 재료 단위) (Phase 109) | `char::is_control()`(U+0000~U+001F, U+007F~U+009F) 거절 — 줄바꿈·탭 포함(앞뒤에 있으면 공백 제거로 사라짐). `msg`: `String should match pattern '^[^\x00-\x1F\x7F-\x9F]*$'` (NUL은 위 Phase 91 메시지). **Phase 116**: AI 추천 부족 재료 장보기 추가(`add-to-shopping`)의 부족 재료 이름(`items[].name`)은 AI가 만든 값이라 거절하지 않고 제어 문자를 공백으로 바꿔 저장(`server/src/ai/schema.rs` `strip_required(generated)`, 직접 입력 `POST /shopping-items` 이름은 그대로 거절) | `string_pattern_mismatch` |
| 제어 문자 — 여러 줄 필드(품목·장보기·묶음 메모, 소비·폐기 `note`, 의견 본문, AI 메뉴 `style_preference`, 부족 재료 메모) (Phase 109) | 줄바꿈(`\n`)·탭(`\t`)만 허용, 그 밖의 제어 문자(`\r` 포함) 거절. `msg`: `String should match pattern '^[^\x00-\x08\x0B-\x1F\x7F-\x9F]*$'`. 메모 길이는 공백 제거 뒤에 셈(묶음 메모 포함) | `string_pattern_mismatch` |
| 진단 기록 문자열(`POST /diagnostics/reports`, 의견 `app_version`) (Phase 109) | 거절하지 않고 제어 문자를 지움(`summary`·`payload_text`는 줄바꿈·탭 유지). 공백뿐인 선택 필드(`device_model`·`android_version`·`summary`·의견 `app_version`)는 `null` | — |
| 날짜 — 품목 `expiry_date`(생성·수정), 묶음 `expiry_date`·`opened_at`(생성 `lots[]`·추가·수정·개봉), 장보기 → 재고 `items[].expiry_date` (Phase 109) | `1900-01-01 <= 날짜 <= 9999-12-31`. 기원전 날짜(PostgreSQL `500`)·0년·먼 미래 날짜 거절. `msg` 예: `Input should be greater than or equal to 1900-01-01` | `greater_than_equal` / `less_than_equal` |
| 카테고리 이름 — 생성·수정 (Phase 109) | 정규화 후 대소문자를 무시해 비교(`Snack`·`snack`은 같은 이름, 같은 카테고리의 대소문자만 바꾸는 것은 허용). 위반 시 `409 CATEGORY_NAME_DUPLICATE` | — |
| 사진 업로드 주소 크기 — `POST /items/photo-upload-url` `detail_size_bytes`·`thumb_size_bytes` (Phase 108) | `> 0` 이고 업로드와 같은 설정 값 `MEDIA_MAX_DETAIL_BYTES`(기본 512000)·`MEDIA_MAX_THUMB_BYTES`(기본 102400) 이하 | `greater_than` / `less_than_equal` |

---

## 2. 엔드포인트 목록

### 2.1 시스템 / 헬스체크 / 릴리즈
| Method | Endpoint | 설명 | 인증 |
|---|---|---|---|
| `GET` | `/health` | 서버 및 DB 상태, 점검 모드(`maintenance`), 최소 앱 버전(`min_android_version_code`), 최신 앱 버전 코드/이름(`latest_android_version_code`, `latest_android_version_name`) 확인. **보안상 APK 다운로드 URL(`android_download_url`)이나 비밀 경로(`APK_DOWNLOAD_PATH`), DB 장애(`503`) 내부 예외 문자열(`detail`)은 노출하지 않음**. Phase 81: 최신 버전은 `/releases/android/latest`와 같은 검사(안전한 파일 이름·APK 파일 있음)를 통과할 때만 알림. 점검 모드에서는 이 경로와 `/releases/*` 외의 모든 API가 `503 MAINTENANCE`. **Phase 129**: 동시 요청 상한(`503 SERVER_BUSY`)에서 제외하고, DB 확인 결과를 5초 동안 재사용(응답 모양은 같음) | 불필요 |
| `GET` | `/releases/android/latest` | 최신 Android APK 메타데이터(`min_android_version_code`, `latest_android_version_code`, `latest_android_version_name`, `sha256`, `size_bytes`, `download_url`) 조회 (**IP Rate Limit 적용**). 최신 버전 정보가 없거나 APK 파일이 없으면 `200`으로 `min_android_version_code`만 채우고 나머지는 `null` | 필요 |
| `GET` | `/releases/android/latest.apk` | 최신 Android 서명 APK 파일 스트리밍 다운로드 (`Cache-Control: private, no-store`, `X-Content-Type-Options: nosniff`, 경로 순회 차단 및 **IP Rate Limit 적용**). 최신 버전 정보나 APK 파일이 없으면 `404 RELEASE_NOT_FOUND` | 필요 |

### 2.2 인증 (`auth`)
> **Rate Limiting**: `/auth/*` 엔드포인트는 IP 기준 분당 요청 횟수 제한을 적용하며 초과 시 `429 RATE_LIMITED`를 반환합니다.

| Method | Endpoint | 설명 | 인증 |
|---|---|---|---|
| `POST` | `/auth/register` | 가족 등록코드(`FAMILY_REGISTRATION_CODE`) 검증 및 최대 인원(`MAX_REGISTERED_USERS`, 기본 2명, 동시 가입 시에도 보장 — Phase 51) 확인 후 아이디·비밀번호 계정 생성(`201 Created`) 및 JWT 발급. 에러: `REGISTRATION_DISABLED`(403), `INVALID_REGISTRATION_CODE`(403), `REGISTRATION_CLOSED`(403), `INVALID_NICKNAME`(400, 앞뒤 공백을 빼면 빈 닉네임), `INVALID_PASSWORD`(400, 공백만 있는 비밀번호), `USERNAME_ALREADY_EXISTS`(409), `AUTH_BUSY`(503, 비밀번호 해시 차례를 5초 안에 얻지 못함 — `AUTH_HASH_MAX_CONCURRENCY`, Phase 90) | 불필요 |
| `POST` | `/auth/login` | 아이디·비밀번호(`scrypt` 상수시간 검증) 로그인 및 JWT 발급(`200 OK`). 5회 실패 시 15분 계정 잠금(잠금이 끝난 뒤의 첫 실패는 1회로 다시 셈, Phase 50). 에러: `INVALID_CREDENTIALS`(401), `ACCOUNT_LOCKED`(429, 문구에 남은 분·`details.retry_after_seconds`에 남은 초, Phase 111), `AUTH_BUSY`(503, 해시 차례를 얻지 못함 — 실패 횟수에 세지 않음, Phase 98) | 불필요 |
| `POST` | `/auth/refresh` | Refresh Token으로 새 Access/Refresh Token **DB 조건부 `UPDATE ... WHERE revoked_at IS NULL` 기반 원자적 재발급** (Rotation). **이미 폐기된 토큰 재사용 감지 시(유예 윈도우 외) 해당 사용자의 전체 Refresh Token 일괄 폐기**. **Phase 76: 회전으로 폐기된 토큰을 유예 시간(`AUTH_REFRESH_REUSE_GRACE_SECONDS`, 기본 120초) 안에 다시 보내고 후속 토큰이 살아 있으면 응답 유실로 보고 새 토큰 쌍을 `200`으로 재발급**. 요청 `{"refresh_token": "..."}`. 에러: 없는·만료된·폐기된(유예 밖 재사용 포함) 토큰 `401 INVALID_REFRESH_TOKEN`, 토큰 주인 사용자가 없음 `404 USER_NOT_FOUND`. **Phase 129**: 로그인·가입·체험 로그인·갱신으로 토큰을 발급할 때마다 사용자당 살아 있는(폐기·만료 전) 리프레시 토큰을 20개로 맞춰 가장 오래된 것부터 폐기. 이렇게 폐기된 토큰(`replaced_by_id = 0`)을 나중에 보내면 `401 INVALID_REFRESH_TOKEN`만 주고 다른 토큰은 폐기하지 않음(탈취 의심 전체 폐기 대상 아님) | 불필요 |
| `POST` | `/auth/dev-login` | **개발·체험 전용** 닉네임 기반 로그인. 요청 `{"nickname": "1~100자", "email": "선택, 255자 이하"}` → 같은 닉네임(앞뒤 공백 제거, 소문자 비교)이면 기존 사용자, 없으면 새 사용자 생성 후 `/auth/login`과 같은 토큰 응답(`200 OK`, `access_token`·`refresh_token`·`token_type`·`expires_in`·`user`). `ALLOW_DEV_LOGIN=false`이면 `404 NOT_FOUND`. 운영 환경(`APP_ENV`가 `local`이 아님)에서 `ALLOW_DEV_LOGIN=true`이면 서버가 기동을 거부함(`server/src/config.rs` `validate_production_security`) | 불필요 |
| `POST` | `/auth/logout` | 현재 사용자의 본인 소유(`user_id` 일치) Refresh Token 폐기. 요청 본문 `{"refresh_token": "..."}` 필수(빈 값·누락은 `422`). 응답 `200 {"status": "ok"}` — 없는 토큰·이미 폐기된 토큰도 `200`. 다른 사용자의 토큰이면 `403 FORBIDDEN` | 필요 |
| `GET` | `/users/me` | 내 프로필 및 소속 가구 목록 조회 | 필요 |
| `PATCH` | `/users/me` | 닉네임 등 프로필 수정 | 필요 |
| `POST` | `/users/me/password` | **Phase 156** 앱에서 비밀번호 바꾸기. 요청 `{"current_password": "1~128자", "new_password": "8~128자"}`. 지금 비밀번호 확인은 로그인과 **같은 실패 횟수·잠금**을 씀(액세스 토큰만으로 무제한 추측하지 못하게; 잠금은 아이디만 알아도 로그인 경로로 이미 걸 수 있어 새 위험이 아님) + IP 분당 제한(`/auth/*`와 같은 버킷). 성공 `200`: 실패 횟수·잠금을 지우고, 이 사용자의 살아 있는 리프레시 토큰을 **모두** 폐기(`replaced_by_id = -1` — 다른 기기가 나중에 보내도 탈취 의심 전체 폐기 없이 `401 INVALID_REFRESH_TOKEN`만)한 뒤 이 기기용 새 토큰 쌍을 로그인과 같은 모양(`access_token`·`refresh_token`·`token_type`·`expires_in`·`user`)으로 반환. 다른 기기의 액세스 토큰은 만료(기본 30분)까지 남음. 에러: 길이 위반 `422`, 공백만·NUL `400 INVALID_PASSWORD`, 새 비밀번호가 지금과 같음 `400 PASSWORD_UNCHANGED`(이 셋은 시도 횟수에 세지 않음), 틀린 지금 비밀번호 `400 INVALID_CURRENT_PASSWORD`(앱이 토큰 만료로 오해하지 않게 401이 아님; **Phase 157**: 지금 비밀번호가 틀려도 새 비밀번호가 저장된 비밀번호와 같으면 응답 유실 뒤 재시도로 보고 실패로 세지 않은 채 `200` 새 토큰 쌍 — 다른 토큰은 건드리지 않음, 시도 횟수는 두 비교가 모두 틀렸을 때만 셈), 확인한 사이 다른 요청이 먼저 바꿈 `409 PASSWORD_CHANGE_CONFLICT`(Phase 157), 체험 로그인 계정 `400 PASSWORD_NOT_SET`, 잠김 `429 ACCOUNT_LOCKED`(Phase 157: 해시 확인 전에 바로), `503 AUTH_BUSY`. `Idempotency-Key` 대상 아님(응답에 토큰이 있어 저장하지 않음) | 필요 |

### 2.3 가구 및 가족 공유 (`households`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `POST` | `/households` | 새 가구(우리집) 생성 (생성자가 `OWNER`). **Phase 91** 사용자당 소속 가구 20개 상한(넘으면 `409 HOUSEHOLD_LIMIT_REACHED`) | 로그인 사용자 |
| `GET` | `/households` | 내가 속한 가구 목록 조회 | 로그인 사용자 |
| `PATCH` | `/households/{household_id}` | 가구 이름 수정 | `OWNER` |
| `GET` | `/households/{household_id}/members` | 가구 구성원 목록 조회 | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/members/{user_id}` | **Phase 59** 소유자 넘기기. 본문 `{"role": "OWNER"}`만 허용(그 밖의 값·형식 오류 `422`). 대상 구성원을 `OWNER`로, 요청자를 `MEMBER`로 바꿔 방장을 한 명으로 유지하고 활동 기록 `MEMBER`/`OWNER_TRANSFERRED`(`detail`: `from_user_id`, `to_user_id`)를 남김. 응답 `200`: 바뀐 구성원 목록(`GET .../members`와 같은 모양). 에러: 방장이 아니면 `403 FORBIDDEN`(동시에 들어온 다른 넘기기로 이미 방장이 아니게 된 경우 포함), 대상이 구성원이 아니면 `404 MEMBER_NOT_FOUND`, 자기 자신이면 `400 CANNOT_TRANSFER_TO_SELF` | `OWNER` |
| `DELETE` | `/households/{household_id}/members/{user_id}` | 구성원 추방 또는 본인 탈퇴. 유일한 방장은 다른 구성원이 있으면 `400 LAST_OWNER_CANNOT_LEAVE`(먼저 `PATCH`로 넘김). **Phase 59** 마지막 구성원이 나가면 그 가구의 남은 초대 코드를 함께 삭제(가구 데이터는 유지) | `OWNER` 또는 본인 |
| `POST` | `/households/{household_id}/invites` | 초대 코드 생성 (만료시간, 최대 사용 횟수 설정). **Phase 128** 가구당 활성 초대 코드(만료 전·사용 횟수 남음) 최대 10개 — 11번째를 만들면 오류 대신 가장 오래된 활성 코드를 폐기(삭제, 그 코드로 참여하면 `404 INVALID_INVITE_CODE`)하고 새 코드를 만듦. 만료·다 쓴 코드는 세지 않음 | `OWNER` |
| `POST` | `/households/join` | 초대 코드 입력하여 가구 참여 (**원자적 `used_count` 차감 및 무차별 대입 방어용 Rate Limiting 적용**). 에러: 없는 코드 `404 INVALID_INVITE_CODE`, 만료 `400 INVITE_CODE_EXPIRED`, 사용 횟수 초과 `400 INVITE_CODE_EXHAUSTED`, 이미 구성원 `409 ALREADY_HOUSEHOLD_MEMBER`, **Phase 59** 가구에 방장이 없으면 `409 HOUSEHOLD_HAS_NO_OWNER`(사용 횟수 미차감). **Phase 91** 가구 잠금 뒤 초대를 다시 읽어 그사이 지워졌으면 `404 INVALID_INVITE_CODE`, 만료됐으면 `400 INVITE_CODE_EXPIRED`, 소속 가구 20개면 `409 HOUSEHOLD_LIMIT_REACHED`(사용 횟수 미차감) | 로그인 사용자 |

> **Phase 59 가구 행 잠금**: 탈퇴·추방, 참여, 소유자 넘기기, 초대 코드 발급은 PostgreSQL에서 가구 단위 advisory lock(`pg_advisory_xact_lock`, `Members` 범위)을 먼저 잡고(SQLite는 `BEGIN IMMEDIATE`로 직렬화), 잠금 뒤 요청자의 역할을 다시 확인합니다. 마지막 방장의 탈퇴와 참여가 동시에 와도 탈퇴가 먼저면 참여가 거부되고(`404 INVALID_INVITE_CODE` 또는 `409 HOUSEHOLD_HAS_NO_OWNER`), 참여가 먼저면 탈퇴가 `400 LAST_OWNER_CANNOT_LEAVE`로 막혀 방장 없는 구성원이 생기지 않습니다.

### 2.4 보관 장소 트리 (`locations`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/locations` | 가구의 전체 보관 장소 트리 조회 (쿼리 `format=tree\|flat`, 기본 `tree`) | `MEMBER`+ |
| `POST` | `/households/{household_id}/locations` | 새 보관 장소/하위 구역 생성 (`parent_id`, `storage_type`, `icon`, `sort_order` 선택) **Phase 86**: `sort_order`를 보내지 않으면 같은 상위의 마지막 순서 + 1. 에러: `parent_id`가 이 가구에 없으면 `404 PARENT_LOCATION_NOT_FOUND`. **Phase 128** 가구당 200개(넘으면 `409 LOCATION_LIMIT_REACHED`), 깊이 5단계(최상위가 1단계, 응답 `depth`는 0부터라 `depth` 4인 장소 아래에 만들면 `409 LOCATION_DEPTH_LIMIT`) | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/locations/{location_id}` | 이름, 보관 유형(`storage_type`), 아이콘, 정렬 순서, `parent_id`(이동, `change_parent=true`로 최상위 승격 가능) 수정 **Phase 80: `icon`은 보내지 않으면 유지, `null`·`""`이면 지움**. 에러: 장소 없음 `404 LOCATION_NOT_FOUND`, 새 `parent_id`가 이 가구에 없음 `404 PARENT_LOCATION_NOT_FOUND`, 자기 자신이나 하위 장소 아래로 이동 `400 LOCATION_CYCLE_DETECTED`. **Phase 128** 상위를 바꿀 때 옮기는 하위 트리의 가장 깊은 장소가 5단계를 넘으면 `409 LOCATION_DEPTH_LIMIT`(상한 전에 만든 더 깊은 장소는 더 깊어지는 이동만 거절, 이름 수정·얕아지는 이동은 허용) | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/locations/{location_id}` | 보관 장소 삭제 (`strategy=restrict\|move\|cascade`, `move_to_location_id` 선택). `restrict`에서 하위 장소·품목이 있으면 `409 LOCATION_NOT_EMPTY` — 같은 장소에 품목을 넣는 요청과 동시에 오면 먼저 끝난 쪽이 이기고(품목이 먼저면 `409`, 삭제가 먼저면 품목 등록이 `404 LOCATION_NOT_FOUND`), 품목이 조용히 함께 삭제되지 않음(Phase 60) **Phase 80: `restrict`는 진행 중 품목·하위 장소만 막고, 소비·폐기 기록은 상위 장소(없으면 가장 먼저 만든 다른 장소)로 옮긴 뒤 삭제** **Phase 86: `cascade`도 소비·폐기 기록은 지우는 트리 밖 상위 장소(없으면 트리 밖 가장 먼저 만든 장소)로 옮겨 남기고 진행 중 품목·하위 장소만 삭제. 지우면 장소가 하나도 남지 않는 삭제(`restrict`·`cascade`)는 `409 LAST_LOCATION`**. 에러: 장소 없음 `404 LOCATION_NOT_FOUND`, `move`에서 `move_to_location_id`가 없거나 이 가구에 없음 `400 MOVE_TARGET_REQUIRED`, 삭제할 장소 자신이나 그 하위 장소로 옮김 `400 INVALID_MOVE_TARGET`, **Phase 128** `move`로 하위 장소를 옮겨 받을 장소 아래에 붙이면 5단계를 넘을 때 `409 LOCATION_DEPTH_LIMIT` | `MEMBER`+ |

### 2.4.1 커스텀 카테고리 (`categories`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/categories` | 가구별 카테고리 목록 조회 (`sort_order, id` 순, 미등록 시 기본 7종 자동 시드) | `MEMBER`+ |
| `POST` | `/households/{household_id}/categories` | 새 커스텀 카테고리 생성 (`name`, `icon`, `color_hex`, `sort_order` — `201 Created`, 고유 `code` 자동 부여). 같은 이름이 있으면 `409 CATEGORY_NAME_DUPLICATE`(동시 생성도 하나만 성공), 다른 요청과 겹쳐 유니크 제약에 걸리면 `409 CATEGORY_CONFLICT`(Phase 60). 자동 코드(`CUSTOM_` + 8자리) 후보 20개가 모두 기존 코드와 겹치면 `500 CATEGORY_CODE_GENERATION_FAILED`(`server/src/services/categories.rs`, 사실상 발생하지 않음). **Phase 128** 가구당 100개(기본 카테고리 포함 — 기본도 이름 변경·삭제가 되므로 똑같이 셈), 넘으면 `409 CATEGORY_LIMIT_REACHED` | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/categories/{category_id}` | 카테고리 표시 이름(`name`), 아이콘(`icon`), 색상(`color_hex`), 정렬 순서(`sort_order`) 수정. 이름 중복은 `409 CATEGORY_NAME_DUPLICATE`. 바뀐 값이 없으면 활동 기록을 남기지 않음(Phase 60, 보관 장소·장보기 `PATCH`도 같음). 카테고리 없음 `404 CATEGORY_NOT_FOUND` | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/categories/{category_id}` | 카테고리 삭제 (`move_to_code` 쿼리로 소속 품목·장보기 항목 일괄 이관, 기본값 `ETC`, 마지막 1개 삭제 시 `400 LAST_CATEGORY_CANNOT_DELETE`). 에러: 카테고리 없음 `404 CATEGORY_NOT_FOUND`, `move_to_code`가 삭제 후 남는 카테고리에 없음(삭제 대상 자신 포함) `400 INVALID_MOVE_TARGET` | `MEMBER`+ |

### 2.5 품목 재고 (`items`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/items` | 품목 목록 조회 (필터: `location_id`, `include_sublocations`, `status`, `category`, `q`, `sort`). **Phase 128** `status=CONSUMED`·`DISCARDED`는 필터에 맞는 품목 중 끝난 시각(`finished_at`, 없으면 `updated_at`) 최근 500개만 돌려줌(그 뒤 `sort`로 정렬). `ACTIVE`(기본)는 상한 없이 전부 | `MEMBER`+ |
| `GET` | `/households/{household_id}/items/stats` | 월별 소비·폐기 통계. 쿼리 `month=YYYY-MM`(선택, 기본 KST 이번 달). 그 달(KST 1일 0시 ~ 다음 달 1일 0시)에 소비·폐기된 품목을 소비·폐기 시각(`finished_at`, Phase 54 — 이전에는 `updated_at`이라 사진 정리·카테고리 삭제 등으로 달이 바뀌었음) 기준으로 셈. 응답 `{"month": "2026-12", "consumed_count": 2, "discarded_count": 1, "consumption_rate_percent": 67, "top_discarded_category": "FRESH"}` — 비율은 소비/(소비+폐기)×100 반올림(짝수 쪽), 대상이 없으면 `null`. `top_discarded_category`는 가장 많이 폐기된 카테고리 코드(동률이면 먼저 나온 것, 없으면 `null`). **집계 기준(Phase 118 명시)**: 품목을 마지막 처리 1건으로 셈 — `items.status`가 `CONSUMED`면 소비, `DISCARDED`면 폐기, 월은 `COALESCE(finished_at, updated_at)`(KST). 묶음 일부 폐기·일부 소비는 반영되지 않음(마지막 묶음을 처리한 동작만), 묶음 단위 통계는 보류([06-item-lots.md](../03-features/06-item-lots.md) 2절 규칙 4). 에러: 형식 불일치(`2026-1` 등) `422`, 월이 1~12가 아니면 `400 INVALID_MONTH` | `MEMBER`+ Phase 212: 응답에 `discarded_items`(그 달에 폐기한 품목의 `name`·`category`, 최근에 등록한 것부터 최대 30개 — `discarded_count` 와 같은 집계) 추가. |
| `GET` | `/households/{household_id}/items/expiring` | 유통기한 임박/만료 품목 조회 (`within_days=7`, WorkManager 동기화용) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/photo-upload-url` | 품목 사진(`detail` 1280px WebP ≤500KB, `thumb` 400px WebP ≤100KB — **Phase 108** 한도는 업로드와 같은 설정 `MEDIA_MAX_DETAIL_BYTES`·`MEDIA_MAX_THUMB_BYTES`로 검사) 직접 업로드용 Pre-signed URL 발급. 응답 `detail_image_key`·`thumb_image_key`·`detail_upload_url`·`thumb_upload_url`·`expires_in_seconds`(300). **Phase 62**: 두 키를 가구·발급자·만료 시각(발급 후 300초)과 함께 `media_uploads`에 기록하며, 발급된 키만 업로드·품목 연결에 쓸 수 있음(2.5.1절 규칙). **Phase 129**: IP 기준 분당 20회(`RATE_LIMIT_MEDIA_UPLOAD_URL_PER_MINUTE`, 초과 `429 RATE_LIMITED`). 가구에 아직 품목에 쓰이지 않은 만료 전 키가 이번 2개를 더해 `MEDIA_MAX_PENDING_KEYS_PER_HOUSEHOLD`(기본 20개 = 사진 10장)를 넘으면 `409 MEDIA_UPLOAD_LIMIT_REACHED`, 사진(상세·미리보기 중 하나라도)이 있는 품목이 `MEDIA_MAX_PHOTOS_PER_HOUSEHOLD`(기본 2000개) 이상이면 `409 MEDIA_QUOTA_EXCEEDED`(한국어 문구에 상한 장수). 두 상한은 `0`이면 끔 | `MEMBER`+ |
| `POST` | `/households/{household_id}/items` | 품목 등록 (`detail_image_key`, `thumb_image_key` 선택 포함). **Phase 62** 사진 키 오류: `400 INVALID_MEDIA_KEY`(형식·가구 불일치, detail 칸에 thumb 키 등 종류 불일치), `400 MEDIA_KEY_NOT_ISSUED`(이 가구에 발급되지 않았거나 정리된 키), `400 MEDIA_NOT_UPLOADED`(발급만 받고 업로드 전), `409 MEDIA_KEY_ALREADY_USED`(다른 품목이 쓰는 키). 가구에 없는 카테고리 코드면 `400 INVALID_CATEGORY`(보내지 않아 기본값 `ETC`인데 `ETC`를 지운 가구는 첫 카테고리로 대체, Phase 80). **Phase 128** 가구당 `ACTIVE` 품목 2000개, 넘으면 `409 ITEM_LIMIT_REACHED`(`lots[]`는 1~20개라 품목당 묶음 상한 50개 안) | `MEMBER`+ |
| `GET` | `/households/{household_id}/items/{item_id}` | 품목 상세 조회 | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/items/{item_id}` | 품목 정보/수량/보관 장소 수정. 사진 교체 `detail_image_key`·`thumb_image_key`(이전 파일 자동 삭제), 사진 삭제 `clear_images: true`. 지금 쓰는 키를 그대로 보내면 변경 없음(Phase 62 이전 키 포함). 새 키는 품목 등록과 같은 검사·오류(Phase 62). 가구에 없는 `category`면 `400 INVALID_CATEGORY`. **Phase 136: `quantity_delta`(소수 둘째 자리 반올림 후 0이 아닌 수, 크기 ≤ 99,999,999.99) — 잠근 지금 수량에 더함(음수는 FIFO 차감, 양수는 가장 최근 묶음), `quantity`와 함께 보내면 `422`(`loc: ["body"]`), 결과가 0 이하면 `422 INVALID_QUANTITY_DELTA`(다 먹음은 소비 API). `ACTIVE`가 아닌 품목에 `quantity`·`quantity_delta`·`expiry_date`·`clear_expiry_date`로 수량·기한을 바꾸려 하면 `409 ITEM_NOT_ACTIVE`("이미 다 쓰거나 버린 품목이라 수량·기한을 바꿀 수 없어요.", 지금 값과 같은 값은 변경으로 보지 않음) — 이름·메모·카테고리·장소·사진은 그대로 수정 가능** | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/consume` | 소비 처리 (`amount` 또는 `remaining_quantity` 지정 시 부분 수량 차감·남은 양 기록, 미지정 또는 0 남김 시 `CONSUMED` 전환, `note` 선택) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/discard` | 폐기 처리 (`DISCARDED` 전환). **Phase 78: 소비·폐기·묶음 수정·개봉·폐기·소비는 품목이 `ACTIVE`가 아니면 `409 ITEM_NOT_ACTIVE`(끝난 품목의 상태·`finished_at`이 바뀌어 지난 통계가 달라지는 것 방지)** | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/restore` | **Phase 154** 다 먹었어요·폐기 되돌리기. 본문 없음, 응답은 품목(`ItemResponse`, `ACTIVE`). 규칙: 같은 가구 품목(아니면 `404 ITEM_NOT_FOUND`), 상태가 `CONSUMED`·`DISCARDED`이고 그 상태를 만든 마지막 끝냄 활동(`CONSUMED`·`DISCARDED`·`LOT_DISCARDED` 중 가장 최근, 상태와 맞아야 함)이 **24시간 안**. 그 활동 기록의 묶음 사용량(`detail.lots`)으로 묶음을 되살림 — 소비는 묶음마다 쓴 양(`consumed`)을 더해 `ACTIVE`, 품목 폐기는 그때 버린 묶음(`lots[].lot_id`, Phase 154부터 기록)을 수량 그대로, 마지막 묶음 폐기(`LOT_DISCARDED`·`item_discarded: true`)는 그 묶음. 품목 `ACTIVE`·`finished_at` 비움(월간 통계에서 빠짐)·수량·기한 캐시 다시 계산, 활동 `RESTORED`(`restored_from`·`activity_id`·`lots`). 앞선 일부 소비는 그대로(마지막 처리만 되돌림), 메모는 그대로. 되돌릴 수 없으면 `409 ITEM_NOT_RESTORABLE`(이미 `ACTIVE`, 24시간 지남, 묶음 기록 없는 옛 기록, 묶음이 바뀜). 가구 `ACTIVE` 품목 2000개 상한(`409 ITEM_LIMIT_REACHED`)도 셈. `Idempotency-Key` 지원 | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/items/{item_id}` | 오등록 품목 영구 삭제 (활동 `DELETED`, 통계에 남지 않음. **Phase 154** 앱 수정 창 `잘못 등록했어요 · 삭제`가 사용) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/lots` | **Phase 36** 묶음 추가 (`201`, 다 먹은 품목이면 `ACTIVE`로 복귀). **Phase 128** 품목당 `ACTIVE` 묶음 50개, 넘으면 `409 LOT_LIMIT_REACHED`. 다 먹은 품목을 되살리면 가구 `ACTIVE` 품목 2000개 상한에 세어 넘으면 `409 ITEM_LIMIT_REACHED` | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/items/{item_id}/lots/{lot_id}` | **Phase 36** 묶음 수량·기한·개봉일·메모 수정 (`clear_*` 지원, 비활성 묶음 `409 LOT_NOT_ACTIVE`) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/lots/{lot_id}/consume` | **Phase 36** 묶음 기준 소비 (`amount`/`remaining_quantity`/`note`) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/lots/{lot_id}/open` | **Phase 36** 개봉: 일부 수량이면 묶음 분할 + 개봉 후 기한 (`409 LOT_ALREADY_OPENED`). **Phase 128** 묶음을 나누는 일부 개봉도 품목당 `ACTIVE` 묶음 50개 상한(`409 LOT_LIMIT_REACHED`, 전부 개봉은 나누지 않아 상관없음) | `MEMBER`+ |
| `POST` | `/households/{household_id}/items/{item_id}/lots/{lot_id}/discard` | **Phase 36** 묶음 폐기 (마지막 묶음이면 품목 `DISCARDED`) | `MEMBER`+ |

> **Phase 36 품목 묶음(로트)**: 모든 `ItemResponse`에 `lots`(ACTIVE 묶음, FIFO 순서)·`lot_count`가 추가되고, 품목 `quantity`·`expiry_date`는 묶음 합계·최솟값 캐시입니다. 품목 생성은 선택 `lots[]`, 품목 소비는 선택 `lot_id`와 FIFO 분배를 지원하며, 묶음이 여러 개인 품목의 `PATCH expiry_date`는 `409 ITEM_HAS_MULTIPLE_LOTS`입니다. 요청·응답·오류 상세는 [품목 묶음 명세 4절](../03-features/06-item-lots.md#4-api-계약)이 기준입니다. 묶음 오류 코드 `422 INVALID_REMAINING_QUANTITY`(남은 양이 합계·묶음 수량보다 큼, 품목 소비도 같음)·`422 INVALID_OPEN_QUANTITY`(개봉 수량이 묶음 수량보다 큼)·`404 LOT_NOT_FOUND`(없거나 다른 품목·가구의 묶음)도 그 문서에 있습니다.

### 2.5.1 품목 사진 파일 (`media`)
`photo-upload-url`이 내려준 `detail_upload_url`·`thumb_upload_url`로 올리고, 품목 응답의 `detail_image_url`·`thumb_image_url`로 받습니다. 미디어 키 형식은 `households/{household_id}/items/{YYYYMMDD}/{32자 hex}_(detail|thumb).webp`이며, 키의 `household_id` 가구 구성원만 접근할 수 있습니다.

| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `PUT` | `/media/upload/{key}` | 본문에 WebP 바이트 그대로(`Content-Type: image/webp`) 업로드 → `200 {"image_key": "...", "status": "uploaded"}`. 상한: `_detail.webp` 500KB(`MEDIA_MAX_DETAIL_BYTES`), `_thumb.webp` 100KB(`MEDIA_MAX_THUMB_BYTES`). IP 기준 분당 30회(`RATE_LIMIT_MEDIA_UPLOAD_PER_MINUTE`, 인증보다 먼저 검사). 에러: `429 RATE_LIMITED`, `401 UNAUTHORIZED`(토큰 없음)·`TOKEN_EXPIRED`·`INVALID_TOKEN`, `400 INVALID_MEDIA_KEY`(키 형식 불일치·경로 탈출), `403 FORBIDDEN`(키의 가구 구성원 아님), `413 MEDIA_FILE_TOO_LARGE`, `400 EMPTY_MEDIA_FILE`(빈 본문), `400 INVALID_MEDIA_FORMAT`(`RIFF....WEBP` 헤더 아님). **Phase 62**: `404 MEDIA_KEY_NOT_ISSUED`(이 가구에 발급되지 않은 키), `403 FORBIDDEN`(같은 가구라도 키를 발급받은 사용자가 아님), `409 MEDIA_ALREADY_UPLOADED`(이미 품목에 연결된 키 — 덮어쓰기 금지), `410 MEDIA_UPLOAD_EXPIRED`(발급 후 300초 지남). 본문을 읽기 전에 한 번, 저장 직전 키 행을 잠그고 한 번 더 확인. **Phase 83**: 크기 초과만 `413`, 본문을 끝까지 받지 못하면(연결 끊김 등) `400 MEDIA_UPLOAD_INCOMPLETE`. 파일은 임시 파일에 쓴 뒤 이름을 바꿔 교체(재업로드 중 읽어도 잘린 파일 없음) | 키를 발급받은 가구 구성원 |
| `GET` | `/media/{key}` | 사진 파일 다운로드 (`Content-Type: image/webp`, `Cache-Control: private, max-age=3600`). `Range` 미지원. 에러: `401`(위와 같음), `400 INVALID_MEDIA_KEY`, `403 FORBIDDEN`, `404 MEDIA_NOT_FOUND`(파일 없음 — 소비·폐기 후 `MEDIA_CLEANUP_RETENTION_DAYS`(기본 30일)가 지나 정리된 `detail` 사진 포함) | 키의 가구 `MEMBER`+ |
| `GET` | `/media/upload/{key}` | FastAPI 호환 경로(FastAPI에서는 이 주소도 `/media/{image_key:path}`로 매칭됨). `GET /media/{key}`와 같은 처리를 하지만 `upload/`를 포함한 경로 전체를 키로 보므로 키 형식(`households/...`)에 맞지 않아, 인증 뒤 항상 `400 INVALID_MEDIA_KEY`. 사진 조회는 `GET /media/{key}`를 씀 | 로그인 사용자 |

> 소비·폐기 후 보관 기간이 지난 품목의 `detail` 사진은 매일 정리 작업이 지우고 `detail_image_key`를 비웁니다. 보관 기간은 소비·폐기 시각(`finished_at`, Phase 54) 기준입니다. 대상을 고른 뒤 그 품목이 다시 `ACTIVE`가 되거나 사진이 바뀌었으면 건드리지 않습니다(Phase 62 — 키·상태·기준 시각이 그대로일 때만 비우고, 비운 경우에만 파일 삭제).

> **사진 키 규칙 (Phase 62)** — 한 키는 한 품목만 씁니다(`media_uploads.claimed_item_id`).
> - **업로드 재시도**: 품목에 연결되기 전에는 키를 발급받은 사용자가 만료 전까지 같은 키로 다시 올릴 수 있고 파일을 덮어씁니다. 서버가 파일을 저장했지만 응답을 받지 못한 네트워크 재시도(OkHttp 자동 재시도)와 토큰 만료 후 재전송(`401` → 갱신 → 같은 요청)을 깨뜨리지 않기 위함입니다. 품목에 연결된 뒤에는 `409 MEDIA_ALREADY_UPLOADED`로 거부합니다.
> - **품목 연결**: 품목 등록·수정은 같은 가구에 발급되고 업로드까지 끝난 키만 받으며, 같은 트랜잭션에서 품목에 연결합니다(PostgreSQL은 키 행 `FOR UPDATE` — 같은 키를 동시에 연결하면 하나만 성공). 발급자가 아니어도 같은 가구 구성원이면 연결할 수 있습니다. 만료(300초)는 업로드에만 적용되고, 업로드한 키는 정리되기 전까지 연결할 수 있습니다.
> - **연결 해제**: 사진 교체·삭제(`clear_images`), 품목 삭제, 보관 장소 `cascade` 삭제, 소비·폐기 후 사진 정리 때 이전 키의 기록을 지우고 커밋 뒤 파일을 지웁니다. 이전 버전에서 두 품목이 같은 키를 쓰게 된 경우 키가 연결된 품목이 아닌 쪽의 교체·삭제는 파일을 남깁니다.
> - **미사용 정리**: 만료 후 24시간이 지나도록 품목에 연결되지 않은 키(업로드 뒤 품목 등록이 실패한 사진, 발급만 받은 키)는 주기 정리 작업이 기록을 지우고 커밋 뒤 파일을 지웁니다.
> - **앱 흐름**: 키 발급 → detail·thumb 업로드 → 품목 등록·수정 순서(`FridgeRepository.uploadItemPhotos`)는 그대로 통과합니다. 등록이 실패해 다시 `등록하기`를 누르면 새 키를 발급받으므로 이전 키는 정리 대상이 됩니다.

### 2.6 변경 이력 (`activities`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/activities` | 가구 내 재고/장소/구성원 변경 이력 커서(Cursor) 기반 페이지네이션 조회 | `MEMBER`+ Phase 217: 쿼리 `item_id`(선택) — 그 품목의 기록만(`entity_type = ITEM`, 품목·묶음 동작 모두). `cursor`·`limit` 와 함께 쓸 수 있음. |

### 2.7 장보기 리스트 (`shopping-items`)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `GET` | `/households/{household_id}/shopping-items` | 가구 공유 장보기 리스트 조회 (미구매 상단 최신순 + 구매 완료 하단 최근 구매순, `purchased_by_nickname` 포함) | `MEMBER`+ |
| `POST` | `/households/{household_id}/shopping-items` | 장보기 품목 추가 (`201 Created`). **Phase 91** 가구당 500개(구매 완료 포함) 상한, 넘으면 `409 SHOPPING_LIMIT_REACHED`(AI 추천 부족 재료 일괄 추가도 같은 상한, 넘으면 전체 롤백). 가구에 없는 카테고리 코드면 `400 INVALID_CATEGORY`(생략 시 `ETC`, `ETC`를 지운 가구는 첫 카테고리로 대체) | `MEMBER`+ |
| `PATCH` | `/households/{household_id}/shopping-items/{shopping_item_id}` | 장보기 품목 정보 수정 및 `is_purchased` 구매 완료/취소 토글 (`purchased_by`, `purchased_at` 자동 기록/초기화). **Phase 91** 보내지 않은 필드는 잠근 뒤 읽은 최신 값을 유지(동시에 바뀐 구매 체크·메모를 되돌리지 않음). 가구에 없는 `category`면 `400 INVALID_CATEGORY` | `MEMBER`+ |
| `DELETE` | `/households/{household_id}/shopping-items/{shopping_item_id}` | 장보기 품목 개별 삭제 (`204 No Content`). **Phase 91** 실제로 지웠을 때만 `DELETED` 기록, 이미 지워졌거나 옮겨졌으면 `404 SHOPPING_ITEM_NOT_FOUND` | `MEMBER`+ |
| `POST` | `/households/{household_id}/shopping-items/clear-purchased` | 구매 완료된 항목 일괄 비우기 (`deleted_count` 반환) | `MEMBER`+ |
| `POST` | `/households/{household_id}/shopping-items/move-to-inventory` | 구매 항목 일괄 입고 (`items[]`: `shopping_item_id`, `location_id`, `expiry_date`, `expiry_type`, **Phase 38** `merge_into_item_id` 선택 → 기존 품목에 묶음 추가, 단위 다르면 `409 MERGE_UNIT_MISMATCH`). **Phase 51** 같은 장보기 항목을 동시에 두 번 입고하면 한 요청만 성공하고 나머지는 `409 SHOPPING_ITEM_ALREADY_MOVED`(전체 롤백, 이미 끝난 뒤 도착하면 `404 SHOPPING_ITEM_NOT_FOUND`). 응답 `moved_count`, `created_item_ids`, `merged_item_ids` ([06-item-lots.md](../03-features/06-item-lots.md) 4.12) **Phase 80: 새 품목 항목의 `expiry_type: NONE` + 기한은 `422`, 기존 품목에 합치는 항목은 `location_id` 값을 검사하지 않음** — 다만 모든 항목에 `location_id`는 필수라 합치는 항목도 빠지면 `422`(`loc: ["body", "items", n, "location_id"]`). 장보기 항목의 카테고리가 가구에 없으면 오류 없이 대체 카테고리로 입고. `items`는 1~50개 — 0개면 `422 too_short`, 51개 이상이면 `422 too_long`(`loc: ["body", "items"]`, 항목 검증 뒤 길이 검사). **Phase 128** 새 품목·다 먹은 품목으로 합치기(되살리기)는 가구 `ACTIVE` 품목 2000개 상한(`409 ITEM_LIMIT_REACHED`), 합치기는 품목당 `ACTIVE` 묶음 50개 상한(`409 LOT_LIMIT_REACHED`) — 하나라도 넘으면 전체 롤백 | `MEMBER`+ |

### 2.8 AI 오늘의 메뉴 추천 (`menu-recommendations`) · 가구 위치 설정(사용 중단)
| Method | Endpoint | 설명 | 권한 |
|---|---|---|---|
| `PATCH` | `/households/{household_id}/location-settings` | **사용 중단(Phase 261–264, 구버전 앱 호환용).** 새 앱은 부르지 않습니다. 본문 `region_name`(100자)·`preferred_marts`(255자)·`partial`을 전과 같이 검사하지만(형식이 틀리면 `422`) **아무것도 저장하지 않고** 가구 응답을 `200`으로 돌려줍니다. 가구 응답의 `region_name`·`preferred_marts`는 항상 `null`입니다 | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-recommendations/status` | AI 서버 설정 상태 및 가구 일일 사용량 조회 (`ai_menu_mode`, `pipeline_mode`, `openai_model`, `fallback_models`, `api_key_configured`, `daiso_mcp_enabled`(Phase 264부터 항상 `false` — 구버전 앱이 읽는 칸), `daily_limit`, `used_today`, `remaining_today`, `resets_at`, `today_recommendation_id` — 민감 키 미노출). **Phase 24 확장: `quotas`(`AiQuotaBucketStatus[]`), `routing_strategy`, `strict_free_tier_guard`, `active_providers`** | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-recommendations/usage` | **Phase 24** 무료 AI 버킷별 잔여 사용량(`quotas`) 및 현재 가구 최근 실행 사용 내역(`recent_runs`, `limit` 1~50, 기본 10), `routing_strategy`, `strict_free_tier_guard`, `quota_reset_timezone`, `resets_at` 조회 | `MEMBER`+ |
| `POST` | `/households/{household_id}/menu-recommendations` | 오늘의 메뉴 추천 생성 (`async_mode=true` 시 즉시 작업 ID·`RUNNING` 반환 후 백그라운드 실행, 고속 구조화 파이프라인 + 자동 모델 폴백). **`selected_item_ids`(선택 주재료 ID 최대 30개, 타 가구·비활성 ID 포함 시 `400 INVALID_SELECTED_ITEMS`) 및 `fridge_only`(기본 `false`, 체크 시 `missing_ingredients` 없음, 빈 냉장고 시 `400 EMPTY_FRIDGE_INVENTORY`, 조합 불가 시 `422 NO_FRIDGE_ONLY_MENU_FOUND` 및 일일 한도 미차감) 지원**. 가구별 락 하에 LLM 호출 전 `RUNNING` 행 원자적 선점 예약으로 경쟁 조건(TOCTOU) 차단, 동기 실패 시 `FAILED` 전환. 가구당 하루 `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD`회(기본 3회, `0`이면 무제한, KST 자정 초기화) 제한 초과 시 `429 AI_DAILY_LIMIT_REACHED`, `exclude_ingredients` 원소당 최대 50자 제한. **Phase 24: `provider_preference`(`auto`\|`openai_bulk`\|`gemini_free`\|`balanced_premium`), 응답 `usage_summary`, 무료 한도 소진 시 `429 AI_FREE_QUOTA_EXHAUSTED`(일일 한도 미차감)**. **Phase 115**: 일반 요청에서 최종 메뉴가 0건이면 `422 NO_MENU_FOUND`(일일 한도 미차감, 비동기 모드는 `status="FAILED"`). **Phase 137**: `async_mode=true`인데 같은 가구에 `AI_MENU_STALE_RUNNING_JOB_MINUTES`(5분) 안에 만든 `RUNNING` 작업이 있으면 새로 만들지 않고 그 작업을 같은 모양으로 돌려줌(`201`, 응답 헤더 `AI-Job-Reused: true`, 일일 한도 다시 차감 안 함, 일일 한도 확인보다 먼저). 동기 요청은 지금과 같음 | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-recommendations` | 가구 공유 AI 메뉴 추천 히스토리 목록 조회 (최신순, 기본 20건, `requested_by_nickname` 포함) | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-recommendations/{recommendation_id}` | 특정 AI 메뉴 추천 상세 및 비동기 작업 상태(`PENDING`/`RUNNING`/`SUCCEEDED`/`FAILED`, `progress_stage`, `error_code`, `error_message`, `requested_by_nickname`) 조회. 기록이 없거나 다른 가구 기록이면 `404 MENU_RECOMMENDATION_NOT_FOUND`(`add-to-shopping`도 같음) | `MEMBER`+ |
| `POST` | `/households/{household_id}/menu-recommendations/{recommendation_id}/add-to-shopping` | 선택한 부족 재료를 가구 공유 장보기 리스트(`shopping_items`)에 일괄 추가 (`201 Created`). **Phase 73: 아직 사지 않은 같은 이름(앞뒤 공백·대소문자 무시)·요청 안 중복은 건너뛰고 응답 `skipped_names`에 담음, `added_count`는 실제 추가 수**. 추천 기록이 없거나 다른 가구 기록이면 `404 MENU_RECOMMENDATION_NOT_FOUND` | `MEMBER`+ |
| `GET` | `/households/{household_id}/menu-preferences` | **Phase 145** 가구 못 먹는 재료 조회 `{"avoid_ingredients": [...], "updated_at": "…" \| null}`(저장한 적 없으면 `[]`·`null`). 구성원이 아니면 `403` | `MEMBER`+ |
| `PUT` | `/households/{household_id}/menu-preferences` | **Phase 145** 가구 못 먹는 재료 저장(전체 덮어쓰기) `{"avoid_ingredients": [...]}` → 조회와 같은 응답(`200`). 앞뒤 공백 제거·빈 값 버림·대소문자 무시 중복 제거 뒤 최대 20개, 각 50자·한 줄, 원래 배열 100개 이하 — 어기면 `422` 검증 오류(`loc`: `["body","avoid_ingredients"]` 또는 `["body","avoid_ingredients", i]`). AI 추천 때 요청 `exclude_ingredients`와 합쳐 프롬프트에 넣고 결과에서 해당 재료를 쓰는 메뉴를 뺌 | `MEMBER`+ |
| `POST` | `/households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/cooked` | **Phase 145** `요리했어요` 기록(본문 없음, `menu_index`는 0부터). 새 기록 `201`, 같은 가구·같은 메뉴(정규화 이름)·같은 KST 날짜 기록이 이미 있으면 그 기록을 `200`(`already_recorded: true`). 추천이 없거나 다른 가구 것이면 `404 MENU_RECOMMENDATION_NOT_FOUND`, 성공(`SUCCEEDED`) 추천이 아니면 `400 MENU_RECOMMENDATION_NOT_SUCCEEDED`, 메뉴 번호가 없으면 `404 MENU_NOT_FOUND`, 번호가 정수가 아니면 `422`. `Idempotency-Key` 지원. 기록은 180일 보존, 최근 3일 기록은 추천 반복 회피에 사용 | `MEMBER`+ |
| `PUT` | `/households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/feedback` | **Phase 164** 메뉴 평가. 본문 `{"rating":"LIKE"\|"DISLIKE"\|null}`(`null`은 취소, 키가 없거나 다른 값이면 `422`). 가구+메뉴 이름 키당 마지막 평가 하나로 덮어씀, `200 {"menu_title","rating","updated_at"}`. 오류는 `cooked`와 같음(`404 MENU_RECOMMENDATION_NOT_FOUND`·`400 MENU_RECOMMENDATION_NOT_SUCCEEDED`·`404 MENU_NOT_FOUND`). `Idempotency-Key` 저장 대상 아님(`PUT`은 다시 보내도 같은 결과). 365일 보존, 별로예요 60일·좋아요 180일이 다음 추천에 반영 | `MEMBER`+ |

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
- **Phase 118**: 반올림(소수 둘째 자리)한 소비량이 0이면(`remaining_quantity`가 지금 수량과 같음) 아무것도 바꾸지 않습니다 — 활동 기록 없음, `note`로 메모를 덮어쓰지 않음, `updated_at` 그대로. 현재 상태를 `200`으로 돌려줍니다(묶음 소비 `.../lots/{lot_id}/consume`도 같음).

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
  "fridge_only": true
}
```
> 위치·지역 칸은 없습니다. 구버전 앱이 보내는 `latitude`·`longitude`·`region_override`는 어떤 값이든 받아들이고 읽지 않습니다(형식·범위 검사 없음, 저장하는 요청 조건에는 키만 남고 값은 `null` — Phase 260·262).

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
  "resolved_region": "대한민국",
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
      "used_expiring_items": ["삼겹살"],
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
      "estimated_missing_cost_online_krw": null,
      "expiring_used_count": 1,
      "dish_type": "볶음"
    }
  ],
  "created_at": "2026-12-08T11:00:00Z"
}
```
> 참고: `resolved_region`은 Phase 262부터 항상 `"대한민국"`입니다(구버전 앱이 필수로 읽는 칸이라 남김, 새 앱은 보여 주지 않음). `missing_ingredients[]`의 `nearby_mart_options`·`online_shopping_options`는 항상 `[]`, 메뉴의 `estimated_missing_cost_nearby_krw`·`estimated_missing_cost_online_krw`는 항상 `null`입니다(Phase 264, 가격 정보 제거 — 예전에 저장된 추천도 같은 값으로 돌려줌).
>
> 참고: `youtube_url`, `youtube_video_id`, `youtube_title`은 선택 필드이며 검증된 유튜브 레시피 영상이 없을 경우 `null`로 반환됩니다(유튜브 호스트 허용 목록 및 oEmbed 실존 검증 적용).

**Phase 23 주요 에러 코드 (`POST /households/{household_id}/menu-recommendations`)**:
| HTTP | Error Code | 발생 조건 | 일일 한도 차감 |
|---|---|---|---|
| `400` | `INVALID_SELECTED_ITEMS` | `selected_item_ids` 중 현재 가구 소속이 아니거나 `ACTIVE` 상태가 아닌 `item_id` 포함 (타 가구 IDOR 차단) | 미차감 |
| `400` | `EMPTY_FRIDGE_INVENTORY` | `fridge_only=true` 요청 시 가구에 `ACTIVE` 재고가 0건인 경우 | 미차감 |
| `422` | `NO_FRIDGE_ONLY_MENU_FOUND` | `fridge_only=true`에서 냉장고 재료 + 기본 양념만으로 조리 가능한 메뉴가 0건인 경우 (비동기 모드에서는 `status="FAILED"` 반환) | 미차감 |
| `422` | `NO_MENU_FOUND` | 일반 요청(`fridge_only=false`)에서 검증 뒤 최종 메뉴가 0건인 경우 (Phase 115, `details`: `fridge_only=false`, `quota_consumed=false`, 비동기 모드에서는 `status="FAILED"`, 그때까지의 AI 사용량은 기록) | 미차감 |
| `429` | `AI_DAILY_LIMIT_REACHED` | 당일(KST) 가구당 허용 횟수(`RUNNING`/`SUCCEEDED`) 도달 | - |
| `504` | `AI_TIMEOUT` | 추천 작업 전체 제한 시간(`AI_MENU_JOB_DEADLINE_SECONDS`, 기본 240초, 정리 기준 5분보다 항상 30초 이상 짧게 보정) 초과 (Phase 56, 비동기 모드에서는 `status="FAILED"`) | 미차감 |
| `504` | `AI_JOB_STALE` | 작업이 끝나기 전에 오래된 작업 정리(`RUNNING` 5분 초과)로 이미 `FAILED` 처리된 경우. 늦게 끝난 결과는 저장하지 않음 (Phase 56) | 미차감 |

**AI 호출 오류 코드 (`POST /households/{household_id}/menu-recommendations`, `server/src/ai/agent.rs`)** — `RUNNING` 선점 뒤 파이프라인 실행 중에 나는 오류입니다. 동기 모드(`async_mode` 생략·`false`)는 작업을 `FAILED`로 기록한 뒤 아래 HTTP 상태의 에러 봉투로 POST에 응답하고(`details`: `stage`, `elapsed_ms` — `AI_NOT_CONFIGURED`는 `stage: "config_check"`만. Phase 119부터 `hint`·`error_type`·`model`은 응답에서 빼고 가려서 서버 로그에만 남김, `client_facing_ai_error`), 비동기 모드(`async_mode=true`, Android 기본)는 POST가 `201 RUNNING`으로 끝나고 `GET /menu-recommendations/{id}` 폴링에서 `status="FAILED"`, `error_code`로 전달됩니다(HTTP 상태 없음). `FAILED` 작업은 일일 횟수에 세지 않습니다.

| HTTP(동기) | Error Code | 발생 조건 | 일일 한도 차감 |
|---|---|---|---|
| `503` | `AI_NOT_CONFIGURED` | `live` 모드 `fast` 파이프라인 실행 시 `OPENAI_API_KEY`·`GEMINI_API_KEY`가 모두 비어 있음 | 미차감 |
| `502` | `AI_AUTH_ERROR` | LLM 제공자 인증 실패(오류에 `authentication`·`api key`·`unauthorized`·`permissiondenied` 포함). Python 워커가 인증 실패를 보고한 경우도 같은 코드(`fast` 폴백 없음) | 미차감 |
| `429` | `AI_RATE_LIMITED` | 제공자 호출 한도·크레딧 초과. 오류 문구의 `ratelimit`·`quota`나 HTTP 상태 `429`로 판정합니다(문구에 `429`가 들어 있는 것만으로는 판정하지 않음, Phase 112). 서버 무료 한도 판정 `AI_FREE_QUOTA_EXHAUSTED`·일일 횟수 `AI_DAILY_LIMIT_REACHED`와 다름 | 미차감 |
| `502` | `AI_MODEL_ERROR` | 모델 없음·잘못된 요청(`notfound`·`model_not_found`·`does not exist`·`badrequest`) | 미차감 |
| `502` | `AI_RECURSION_LIMIT` | 탐색 단계 한도 초과(`recursion`) | 미차감 |
| `502` | `AI_RECOMMENDATION_FAILED` | 위에 해당하지 않는 제공자 오류. 비동기 모드에서는 서버 내부 오류(동기 모드 `500`)도 이 코드로 기록 | 미차감 |

- 제공자 오류 문구에 `timeout`·`timed out`이 있으면 위 표 대신 `504 AI_TIMEOUT`입니다. 판정은 표의 위에서 아래 순서(시간 초과 → 인증 → 호출 한도 → 모델 → 탐색 한도 → 그 밖)입니다.

**구현 확정 사항 (Phase 23)**:
- **검증 순서**: `400 INVALID_SELECTED_ITEMS` / `400 EMPTY_FRIDGE_INVENTORY` 검증은 일일 한도 확인(`429`)과 `RUNNING` 선점보다 먼저 수행되며, `async_mode=true`여도 POST 응답으로 즉시 반환됩니다(레코드 미생성). `INVALID_SELECTED_ITEMS`의 `details`에는 어떤 ID가 잘못되었는지 포함하지 않습니다.
- **`NO_FRIDGE_ONLY_MENU_FOUND`**: 동기 모드는 `422` 에러 봉투(`details`: `fridge_only`, `selected_item_ids`, `quota_consumed=false`), 비동기 모드(Android 기본)는 `201 RUNNING` 이후 `GET /menu-recommendations/{id}` 폴링에서 `status="FAILED"`, `error_code="NO_FRIDGE_ONLY_MENU_FOUND"`로 전달됩니다.
- **요청 스키마 검증 오류**: `selected_item_ids` 31개 이상(중복 제거 후)·0/음수·비정수는 서버 기본 요청 검증 `422` (`{"detail": [...]}`) 형식으로 반환되므로(Phase 25 Rust 서버도 동일 형식 유지), 클라이언트는 HTTP 상태가 아닌 `error.code`로 Phase 23 오류를 구분합니다(일일 한도 미차감).
- **응답 공통 필드**: `fridge_only`, `selected_item_ids`, `selected_item_names`는 `RUNNING`/`FAILED` 레코드에도 포함되며, 생성·단건 조회·목록 조회 응답 모두 동일 스키마를 사용합니다. Phase 23 이전 레코드는 기본값(`false`, `[]`, `null`)으로 역직렬화됩니다.
- **길이 상한**: `youtube_video_id` 11자(`^[A-Za-z0-9_-]{11}$`), `youtube_url` 500자, `youtube_title` 200자, `fallback_notice` 300자.
- **임박 재료 사용·정렬 (Phase 142)**: 메뉴의 `used_expiring_items`는 서버가 실제로 맞춘 냉장고 품목 중 유통기한 D-3 이내(지난 품목 포함, 사용자가 고른 경우) 품목 이름으로 다시 계산합니다(LLM 값 무시). 선택 필드 **`expiring_used_count`**(정수, 그 개수)는 Phase 142 이후 성공 결과의 메뉴마다 있고, 이전 결과에는 없습니다(키 자체가 없음). `prioritize_expiring=true`(기본)면 메뉴는 고른 재료를 많이 쓴 순, 그다음 임박 재료 활용 점수 순으로 정렬됩니다. `missing_ingredients` 중 냉장고에 있는 재료는 `available_ingredients`(`matched_item_id` 포함)로 옮겨집니다(예상 비용 칸 `estimated_missing_cost_*_krw`는 Phase 264부터 항상 `null`).
- **기한 지난 재료 안내 (Phase 142)**: 유통기한이 지난(D<0) `ACTIVE` 품목은 직접 고르지 않았다면 추천 재료에서 빠지고, `fallback_notice`에 `유통기한이 지난 재료 N개는 추천에서 뺐어요(확인 필요): 이름1, 이름2, 이름3, 외 K개`가 붙습니다(다른 안내와 공백으로 이어 300자까지). 기본 양념(냉장고 전용 판정)은 16종으로 늘었습니다(굴소스·맛술·올리고당·깨 추가, [AI 메뉴 추천 명세 2.8절](../03-features/05-ai-menu-recommendation.md)).

### 가구 못 먹는 재료·요리했어요 기록 (Phase 145)

`GET /households/{household_id}/menu-preferences` → `200`
```json
{"avoid_ingredients": ["새우", "땅콩"], "updated_at": "2026-12-18T03:00:00Z"}
```
저장한 적이 없으면 `{"avoid_ingredients": [], "updated_at": null}`. `PUT` 요청 본문은 `{"avoid_ingredients": ["새우", " 땅콩 ", "새우"]}`처럼 보내고, 응답은 정리한 값(`["새우", "땅콩"]`)과 `updated_at`입니다.

`POST /households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/cooked` (본문 없음) → `201`(새 기록) 또는 `200`(같은 날 같은 메뉴가 이미 있음)
```json
{
  "id": 12,
  "household_id": 3,
  "recommendation_id": 45,
  "menu_index": 0,
  "menu_title": "두부 김치찌개",
  "cooked_by": 7,
  "cooked_by_nickname": "민수",
  "cooked_at": "2026-12-18T10:20:00.123456Z",
  "already_recorded": false
}
```
- `recommendation_id`·`cooked_by`·`cooked_by_nickname`은 원래 추천·사용자가 지워지면 `null`일 수 있습니다. `200`이면 처음 기록(누른 사람·시각)을 그대로 돌려줍니다.
- (Phase 152) 같은 첫 기록이 동시에 와 고유 인덱스에 걸려도 `500`이 아니라 먼저 들어간 기록을 `200`(`already_recorded: true`)으로 돌려줍니다(SQLite·PostgreSQL 공통).

**메뉴 평가 (Phase 164)**: `PUT /households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/feedback`

```json
// 요청
{ "rating": "DISLIKE" }
// 응답 200
{ "menu_title": "돼지고기 김치찌개", "rating": "DISLIKE", "updated_at": "2026-12-18T10:20:00.123456Z" }
```
- `{"rating": null}`이면 그 메뉴(이름 키)의 평가를 지우고 `{"menu_title": ..., "rating": null, "updated_at": 지금}`을 돌려줍니다(평가가 없어도 `200`).
- 같은 가구의 같은 메뉴 이름(정규화 키)은 다른 추천·다른 구성원이 평가해도 한 행이며 마지막 평가로 바뀝니다.
- (Phase 165) 메뉴 이름이 공백뿐이라 이름 키가 비면 평가(`PUT .../feedback`)와 `요리했어요`(`POST .../cooked`) 모두 `422 MENU_TITLE_INVALID`(`메뉴 이름이 비어 있어 기록할 수 없습니다.`)로 거절하고 아무것도 저장하지 않습니다. 앱은 같은 메뉴의 평가를 한 번에 하나씩 보내고, 보내는 중 바뀐 값은 끝난 뒤 마지막 값만 새 `Idempotency-Key`로 보냅니다.
- 추천 생성(동기 완료)·상세·목록 응답의 각 메뉴에 이 가구의 평가가 있으면 선택 필드 **`feedback`**(`"LIKE"`/`"DISLIKE"`)이 붙습니다(이름 키가 같은 평가만, 없으면 키 없음).

**추천 결과 메뉴 `reason_line` (Phase 145)**: 메뉴마다 선택 문자열 필드(최대 40자). 서버가 `임박 재료 활용 · 두부 D-1, 우유 D-2`(D≤3 냉장고 재료, 오늘은 `D-Day`, 3개 이상이면 ` +N`) → `고른 재료 사용 · 감자` → `냉장고 재료만` → `N분 요리`(15분 이하) 중 앞선 1~2개를 ` · `로 이어 만듭니다. 해당하는 것이 없거나 Phase 145 이전 결과면 키가 없습니다. 앱은 있으면 이 값을 우선 씁니다.
**메뉴 종류 `dish_type`·양 부족 `insufficient`·조리 시간 (Phase 150)**: 메뉴마다 선택 문자열 필드 **`dish_type`**(서버가 메뉴 이름으로 붙인 종류, `국물`·`볶음`·`구이`·`조림`·`무침/나물`·`면`·`밥`·`전`·`샐러드`·`기타` 중 하나, 최대 20자)가 붙습니다. `available_ingredients[]`에는 선택 불리언 필드 **`insufficient`**가 필요량(`required_amount`)과 냉장고 보유량(`fridge_quantity`·`fridge_unit`)이 같은 단위(`g`/`kg`, `ml`/`l`, `개`/`ea`)로 읽히고 보유가 모자랄 때만 `true`로 붙고, 그 밖에는 키가 없습니다(`false`는 보내지 않음). 양 부족 재료가 있으면 `reason_line` 끝에 ` · 양 부족 가능`이 40자 안일 때만 붙습니다(다른 이유가 없으면 `양 부족 가능`만). 요청 `max_cook_minutes`(M)가 있으면 `cook_minutes`(C)가 C > M × 1.2 그리고 C > M + 10인 메뉴는 빼고 `fallback_notice`에 `조리 시간이 긴 메뉴 N개를 뺐어요`를 붙입니다(조리 시간이 없는 메뉴는 유지, 모두 빠지면 아래와 같은 `422`). 위 두 메뉴가 같은 종류면 같은 반복 등급·같은 고른 재료 수의 다른 종류 메뉴 하나가 둘째로 올라오고, 같은 점수 안에서는 최근 60일 요리했어요 기록에 많은 종류가 조금 앞섭니다. Phase 150 이전 결과에는 두 키가 없습니다(앱은 모르는 키를 무시).
**추천 반복 회피·못 먹는 재료 (Phase 145)**: 최근 7일 성공 추천의 메뉴(15개)와 같거나 거의 같은 이름(정규화 후 같거나 한쪽이 다른 쪽을 품음)은 결과 뒤로, 3일 안에 요리했어요 기록한 메뉴는 그보다 더 뒤로 보냅니다(같은 등급 안에서는 Phase 142 순서, 모두 같은 등급이면 그대로). 가구 못 먹는 재료와 요청 `exclude_ingredients`를 합쳐(가구 저장분 먼저) 재료 매칭(동의어·상위→하위 포함, 금지 쌍 제외)으로 해당 재료를 쓰는 메뉴를 빼고 `fallback_notice`에 `못 먹는 재료(새우, 땅콩)가 들어간 메뉴 N개를 뺐어요`를 붙입니다. 모두 빠지면 `422 NO_MENU_FOUND`(냉장고 전용은 `NO_FRIDGE_ONLY_MENU_FOUND`, 한도 미차감). 저장되는 요청 조건(`request_context_json`)은 앱이 보낸 값 그대로입니다.

**요청 조건 `request_conditions` (Phase 152)**: 추천 응답(`MenuRecommendationResponse` — 생성·단건 조회·목록 조회, 비동기 `RUNNING` 응답 포함)의 맨 뒤에 선택 객체 필드가 붙습니다. 저장된 요청(`request_context_json`)에서 읽으며, 앱이 카드 조리 시간이 그 추천의 조건보다 긴지(`조건보다 김`) 보이는 데 씁니다.

```json
"request_conditions": {
  "servings": 2,
  "max_cook_minutes": 30,
  "fridge_only": false,
  "prioritize_expiring": true
}
```

- `servings`: 정수, `max_cook_minutes`: 정수 또는 `null`(조건 없음), `fridge_only`·`prioritize_expiring`: 불리언.
- 저장된 요청이 JSON 객체가 아니거나 `servings`가 정수가 아니거나 값의 형식이 틀리면 키 자체가 없습니다. 예전 기록에 없는 키는 요청 기본값(`max_cook_minutes` `null`, `fridge_only` `false`, `prioritize_expiring` `true`)으로 채웁니다. 앱은 키가 없으면 조건 비교를 하지 않습니다.

### AI 메뉴 추천 무료 한도 · 티어드 라우팅 (`Phase 24`)

**1) 요청 필드 추가 (`POST /households/{household_id}/menu-recommendations`)**:
```json
{
  "servings": 2,
  "selected_item_ids": [105, 108],
  "fridge_only": false,
  "provider_preference": "auto"
}
```
- `provider_preference`: `"auto"` | `"openai_bulk"` | `"gemini_free"` | `"balanced_premium"` (그 외 값은 `422`). 생략하거나 `null`이면 서버 기본 전략(`AI_ROUTING_STRATEGY`, 기본 `"auto"`)을 사용하며, Android는 사용자가 고른 값을 항상 명시해 보냅니다. 요청 컨텍스트(`request_context_json`)에 함께 저장되고, 값이 없는 과거 레코드는 `/usage`의 `recent_runs[].provider_preference`에 `"auto"`로 표시됩니다.

**2) `MenuRecommendationResponse.usage_summary` (생성·단건 조회·목록 조회 공통)**:
```json
{
  "id": 43,
  "status": "SUCCEEDED",
  "model_name": "gpt-5.6-luna",
  "usage_summary": {
    "total_tokens": 21480,
    "input_tokens": 16920,
    "output_tokens": 4560,
    "search_calls": 2,
    "models_used": ["gemini-3.8-flash", "gpt-5.6-luna"],
    "breakdown": [
      {
        "provider": "gemini_free",
        "model_name": "gemini-3.8-flash",
        "task_role": "RECIPE_RESEARCH",
        "request_count": 2,
        "input_tokens": 3820,
        "output_tokens": 1210,
        "total_tokens": 5030,
        "search_calls": 2
      },
      {
        "provider": "openai_bulk",
        "model_name": "gpt-5.6-luna",
        "task_role": "SYNTHESIS",
        "request_count": 1,
        "input_tokens": 13100,
        "output_tokens": 3350,
        "total_tokens": 16450,
        "search_calls": 0
      }
    ]
  }
}
```
- (Phase 148) Python 워커(`deepagents`) 결과이면 `usage_summary.route`(선택) `{"tier": "lite"|"standard"|"deep", "reason", "decided_by": "rules"|"model", "escalated_from"?}`가 붙습니다(`price_lookup` 칸은 Phase 264에서 제거 — 예전 결과에 저장돼 있어도 돌려주지 않음)(워커 결정 노드가 고른 실행 등급, 저장 결과 메타데이터에서 읽음). `fast`·`stub` 결과에는 키가 없습니다. `breakdown[].task_role`에는 워커의 결정 모델 호출 `DECISION`이 올 수 있습니다.
- `usage_summary`는 해당 `recommendation_id`의 `ai_usage_logs`를 `(provider, model_name, task_role)` 단위로 합산한 값입니다. `RUNNING` 중에는 그때까지의 부분 합계이며, 사용 기록이 없으면(`stub` 모드, Phase 24 이전 레코드) 모든 수치 `0`, `models_used=[]`, `breakdown=[]`입니다.
- `models_used`는 중복 제거 후 이름순 정렬, `breakdown`은 호출 순서(첫 호출 시각)순입니다.
- `model_name`(기존 필드)은 `SYNTHESIS` 단계를 실제로 처리한 모델입니다. `RUNNING`(및 완료 전 `FAILED`) 레코드에는 자리표시로 `openai_bulk` 모델(`OPENAI_BULK_MODEL`)이 들어갑니다. `stub` 모드는 `"{OPENAI_MODEL}-stub"`입니다.

**3) `AiQuotaBucketStatus` 스키마** (`/status`·`/usage` 공통):

| 필드 | 타입 | 설명 |
|---|---|---|
| `bucket` | `string` | `"openai_bulk"` \| `"openai_premium"` \| `"gemini_free"` |
| `label` | `string` | 화면 표시명 (예: `"OpenAI 대량 (무료)"`) |
| `model_name` | `string` | 버킷 모델 (예: `"gpt-5.6-luna"`) |
| `configured` | `boolean` | API 키 설정 여부 |
| `token_limit` | `integer` | 일일 토큰 한도 |
| `tokens_used` | `integer` | 현재 리셋 주기 사용 토큰 |
| `tokens_remaining` | `integer` | `max(0, token_limit - tokens_used)` |
| `token_usage_percent` | `number` | 소수점 1자리 (`0.0`~`100.0`) |
| `request_limit` | `integer \| null` | 일일 요청 한도 (`null` = 요청 수 한도 없음, OpenAI 버킷) |
| `requests_used` | `integer` | 현재 리셋 주기 요청 수 |
| `requests_remaining` | `integer \| null` | `request_limit`이 `null`이면 `null` |
| `search_limit` | `integer` | 일일 웹검색 한도 (`0` = 검색 사용 안 함, `strict` 모드의 OpenAI 버킷) |
| `searches_used` | `integer` | 현재 리셋 주기 검색 수 |
| `searches_remaining` | `integer` | `max(0, search_limit - searches_used)` |
| `status` | `string` | `"AVAILABLE"` \| `"LOW"` \| `"EXHAUSTED"` \| `"UNCONFIGURED"` |
| `resets_at` | `string` (ISO-8601 UTC) | 이 버킷의 다음 리셋 시각 |

- `status` 판정: 키 미설정 → `UNCONFIGURED`; 토큰·요청 중 하나라도 `한도 × (100 - AI_QUOTA_SAFETY_MARGIN_PERCENT)%` 이상 사용 → `EXHAUSTED`; 사용률 `AI_QUOTA_LOW_PERCENT`(기본 80%) 이상 → `LOW`; 그 외 `AVAILABLE`. 웹검색 한도 소진만으로는 `EXHAUSTED`가 되지 않습니다(검색 없이 진행).
- API 키·내부 추정치는 응답에 포함하지 않습니다.

**4) `GET /households/{household_id}/menu-recommendations/status` 확장 (`200 OK`)** — 기존 필드는 그대로 유지:
- `pipeline_mode`는 설정값이 아닌 **실효값**입니다(Phase 26): `AI_MENU_PIPELINE=deepagents`이고 `PY_AI_WORKER_URL`이 설정된 경우에만 `"deepagents"`(Python AI 워커 위임), 워커 미설정 상태의 `deepagents`는 `"fast"`로 반환합니다. 필드·타입은 변경 없음. ([AI 명세 2.6절](../03-features/05-ai-menu-recommendation.md))
```json
{
  "ai_menu_mode": "live",
  "pipeline_mode": "fast",
  "openai_model": "gpt-5.6-luna",
  "fallback_models": [],
  "api_key_configured": true,
  "daiso_mcp_enabled": false,
  "daily_limit": 3,
  "used_today": 0,
  "remaining_today": 3,
  "resets_at": "2026-12-08T15:00:00Z",
  "today_recommendation_id": null,
  "routing_strategy": "auto",
  "strict_free_tier_guard": true,
  "active_providers": ["openai_bulk", "openai_premium", "gemini_free"],
  "quotas": [
    {
      "bucket": "openai_bulk",
      "label": "OpenAI 대량 (무료)",
      "model_name": "gpt-5.6-luna",
      "configured": true,
      "token_limit": 2000000,
      "tokens_used": 184320,
      "tokens_remaining": 1815680,
      "token_usage_percent": 9.2,
      "request_limit": null,
      "requests_used": 11,
      "requests_remaining": null,
      "search_limit": 0,
      "searches_used": 0,
      "searches_remaining": 0,
      "status": "AVAILABLE",
      "resets_at": "2026-12-09T00:00:00Z"
    },
    {
      "bucket": "openai_premium",
      "label": "OpenAI 상위 (무료)",
      "model_name": "gpt-6-luna",
      "configured": true,
      "token_limit": 250000,
      "tokens_used": 205000,
      "tokens_remaining": 45000,
      "token_usage_percent": 82.0,
      "request_limit": null,
      "requests_used": 4,
      "requests_remaining": null,
      "search_limit": 0,
      "searches_used": 0,
      "searches_remaining": 0,
      "status": "LOW",
      "resets_at": "2026-12-09T00:00:00Z"
    },
    {
      "bucket": "gemini_free",
      "label": "Gemini 무료",
      "model_name": "gemini-3.8-flash",
      "configured": true,
      "token_limit": 1000000,
      "tokens_used": 30120,
      "tokens_remaining": 969880,
      "token_usage_percent": 3.0,
      "request_limit": 20,
      "requests_used": 6,
      "requests_remaining": 14,
      "search_limit": 20,
      "searches_used": 4,
      "searches_remaining": 16,
      "status": "AVAILABLE",
      "resets_at": "2026-12-09T08:00:00Z"
    }
  ]
}
```
- `routing_strategy`: 서버 기본 라우팅 전략(`AI_ROUTING_STRATEGY`, 기본 `"auto"`). 요청에 `provider_preference`가 없을 때 사용됩니다.
- `strict_free_tier_guard`: `AI_STRICT_FREE_TIER_GUARD` 값.
- `active_providers`: `status`가 `AVAILABLE` 또는 `LOW`인 버킷 키 목록 (라우팅 후보).
- `openai_model`(기존 필드)은 Phase 24부터 `openai_bulk` 버킷 모델을 나타냅니다.
- `gemini_free` 버킷의 `model_name`은 기본 모델(`GEMINI_MODEL`, 기본 `gemini-3.8-flash`)입니다. 폴백 모델(`GEMINI_FALLBACK_MODELS`, 기본 `gemini-3.5-flash-lite,gemini-4-hydrogen`) 사용량도 같은 버킷에 합산되며, 실제 호출 모델은 `usage_summary.breakdown[].model_name`·`models_used`에 표시됩니다.
- `quotas`는 항상 `openai_bulk`, `openai_premium`, `gemini_free` 순서로 3개를 반환합니다(미설정 버킷 포함).

**5) 신규 `GET /households/{household_id}/menu-recommendations/usage?limit=10` (`200 OK`)**:
- 쿼리 `limit`: `1`~`50`, 기본 `10`. 라우터에서 `/{recommendation_id}`보다 **먼저 선언**해 `usage`가 ID 경로로 해석되지 않게 합니다.
```json
{
  "routing_strategy": "auto",
  "strict_free_tier_guard": true,
  "quota_reset_timezone": "UTC",
  "resets_at": "2026-12-09T00:00:00Z",
  "quotas": [
    { "bucket": "openai_bulk", "label": "OpenAI 대량 (무료)", "model_name": "gpt-5.6-luna", "configured": true, "token_limit": 2000000, "tokens_used": 184320, "tokens_remaining": 1815680, "token_usage_percent": 9.2, "request_limit": null, "requests_used": 11, "requests_remaining": null, "search_limit": 0, "searches_used": 0, "searches_remaining": 0, "status": "AVAILABLE", "resets_at": "2026-12-09T00:00:00Z" }
  ],
  "recent_runs": [
    {
      "recommendation_id": 43,
      "status": "SUCCEEDED",
      "provider_preference": "auto",
      "requested_by_nickname": "엄마",
      "created_at": "2026-12-08T11:00:00Z",
      "usage_summary": {
        "total_tokens": 21480,
        "input_tokens": 16920,
        "output_tokens": 4560,
        "search_calls": 2,
        "models_used": ["gemini-3.8-flash", "gpt-5.6-luna"],
        "breakdown": []
      }
    }
  ]
}
```
- `quotas`: `/status`와 동일한 3개 버킷 (예시는 1개만 표기). 무료 한도는 서버 전체 기준입니다.
- `recent_runs`: **현재 가구**의 추천 실행만 최신순으로 반환합니다(타 가구 사용 내역 미노출). `usage_summary`는 2)와 같은 스키마이며 목록에서도 `breakdown`을 포함합니다.
- `quota_reset_timezone`: OpenAI 버킷 리셋 기준 시간대(`OPENAI_QUOTA_RESET_TIMEZONE`, 기본 `"UTC"`). `gemini_free`는 `GEMINI_QUOTA_RESET_TIMEZONE`(기본 `America/Los_Angeles`) 기준이며, **버킷별 정확한 리셋 시각은 각 `quotas[].resets_at`**을 따릅니다.
- `resets_at`: **쓸 수 있는 버킷(`configured`이고 `token_limit` > 0)** 중 가장 이른 다음 리셋 시각(Phase 104). 쓸 수 있는 버킷이 없으면 전체 버킷 중 가장 이른 시각.

**6) 에러 코드 `429 AI_FREE_QUOTA_EXHAUSTED`**:
```json
{
  "error": {
    "code": "AI_FREE_QUOTA_EXHAUSTED",
    "message": "오늘 사용할 수 있는 무료 AI 사용량을 모두 사용했습니다. 리셋 이후 다시 시도해 주세요. (오늘 추천 횟수는 차감되지 않았습니다)",
    "request_id": "a1b2c3d4e5f6",
    "details": {
      "exhausted_buckets": ["openai_bulk", "gemini_free"],
      "strict_free_tier_guard": true,
      "provider_preference": "auto",
      "resets_at": "2026-12-09T00:00:00Z",
      "quota_consumed": false
    }
  }
}
```

| HTTP | Error Code | 발생 조건 | 일일 한도 차감 |
|---|---|---|---|
| `429` | `AI_FREE_QUOTA_EXHAUSTED` | `AI_STRICT_FREE_TIER_GUARD=true`이고 필수 단계(`SYNTHESIS`)를 처리할 수 있는 무료 버킷이 없음. 실행 전 판정은 `RUNNING` 선점 **전에** 반환(레코드 미생성), 실행 중 소진은 `FAILED`로 기록(비동기 모드는 폴링 결과 `status="FAILED"`, `error_code="AI_FREE_QUOTA_EXHAUSTED"`) | 미차감 |

- `details.resets_at`: `exhausted_buckets` 중 가장 이른 리셋 시각.
- **`AI_DAILY_LIMIT_REACHED`와 같은 `429`를 쓰므로** 클라이언트는 HTTP 상태가 아닌 `error.code`로 구분합니다.
- 검사 순서: `400 INVALID_SELECTED_ITEMS` / `400 EMPTY_FRIDGE_INVENTORY` → `429 AI_DAILY_LIMIT_REACHED` → `429 AI_FREE_QUOTA_EXHAUSTED` → `RUNNING` 선점.

### 원격 진단 리포트 전송 및 조회 (`POST/GET /diagnostics/reports`, Phase 18)
- **목적**: Git 저장소 쓰기 키 노출 없이 앱 내 진단·오류 로그를 서버 DB에 안전하게 보관(14일 TTL 자동 만료)하고, 개발 PC에서 CLI(`scripts/fetch_diagnostics.py`)로 조회합니다.
- **보안 규격**:
  - 인증된 가족 계정(`Authorization: Bearer <access_token>`)만 호출 가능
  - IP 기준 Rate Limit(`rate_limit_diagnostic_report_per_minute`, 기본 분당 5회)
  - 본문 길이: `payload_text`는 1~65,536자(넘으면 `422`). 마스킹 뒤 `DIAGNOSTIC_REPORT_MAX_CHARS`(기본 32,768자)를 넘으면 거절하지 않고 앞부분만 남겨 끝에 `\n... [TRUNCATED]`를 붙여 저장(`summary`는 300자로 자름)
  - 앱 전송 전 + 서버 저장 전 이중 정규식 마스킹(`Bearer ...`, `token`, `password`, `Cookie`, `api_key`, 이메일 등 → `[REDACTED]`)
- **`POST /api/v1/diagnostics/reports`** (`201 Created`):
  - 사용자별 최근 24시간 20건 초과 시 `429 DAILY_SUBMISSION_LIMIT`(Phase 71, IP당 분당 제한 `429 RATE_LIMITED`와 별개)
  - 앞뒤 공백 제거·마스킹 뒤 `payload_text`가 비면 `400 EMPTY_DIAGNOSTIC_REPORT`
  - Request: `{ "app_version": "0.1.42 (42)", "device_model": "SM-S911N", "android_version": "15", "event_count": 3, "summary": "...", "payload_text": "..." }`
  - Response: `{ "id": 12, "created_at": "...", "expires_at": "..." }`
  - **앱 동작 (Phase 82)**: 전송에 성공하면 보낸 기록만 기기에서 지워 같은 보고를 다시 보내지 않습니다(보내는 사이 새로 생긴 기록은 남김).
- **`GET /api/v1/diagnostics/reports?limit=20`** (`200 OK`):
  - 최근 저장된(만료되지 않은) 진단 리포트 목록을 최신순으로 반환하며 `limit_inbox` Rate Limit(분당 30회)을 적용합니다.
  - **권한 분리**: 로컬 훅/CLI 전용 `X-Inbox-Key: <INBOX_READ_KEY>` 또는 `INBOX_ADMIN_USERNAMES` 운영자 계정은 전체 리포트를 조회하고, 일반 앱 JWT 사용자는 본인(`user_id`)이 제출한 리포트만 조회할 수 있습니다(일반 가구/재고 API는 `X-Inbox-Key`로 접근 불가).
  - **`401 INVALID_INBOX_KEY`**: `X-Inbox-Key` 헤더를 보냈는데 값이 `INBOX_READ_KEY`와 다르거나 서버 키가 비었거나 24자 미만이면 JWT로 넘어가지 않고 바로 거절합니다(`server/src/auth.rs` `InboxPrincipal`). `GET /diagnostics/reports`, `GET /feedback`, `PATCH /feedback/{id}`에 같습니다.

### 인앱 기능 제안 · 개발 메모 (`POST/GET/PATCH/DELETE /feedback`, Phase 19)
- **목적**: 앱 사용 중 필요한 기능이나 개선 사항을 바로 메모해 서버 DB에 저장하고, 개발 PC에서 CLI(`scripts/fetch_feedback.py`)로 조회해 개발에 반영합니다.
- **보안 규격**: 인증된 가족 계정(`Authorization: Bearer <access_token>`) 전용, 등록 시 민감정보 마스킹 및 Rate Limit(등록 분당 5회, 인박스 조회/상태 변경 `limit_inbox` 분당 30회) 적용.
- **`POST /api/v1/feedback`** (`201 Created`): `{ "category": "FEATURE|BUG|UI", "title": "...", "content": "...", "app_version": "..." }`
  - 사용자별 최근 24시간 20건 초과 시 `429 DAILY_SUBMISSION_LIMIT`(Phase 71)
  - 앞뒤 공백 제거·마스킹 뒤 제목이나 내용이 비면 `400 INVALID_FEEDBACK`
  - **앱 동작 (Phase 82)**: 올리기에 성공했을 때만 제목·내용 입력란을 비웁니다. `429`·네트워크 실패면 쓴 글을 남기고, 기다리는 사이 고친 글도 지우지 않습니다.
- **`GET /api/v1/feedback?status=OPEN&limit=50`** (`200 OK`): 최신순 목록 반환 (`status` 생략 시 전체. `X-Inbox-Key`·`INBOX_ADMIN_USERNAMES` 운영자는 전체, 일반 JWT 사용자는 본인 작성분만 조회)
  - `status`는 `OPEN`·`IN_PROGRESS`·`DONE` 중 한 값만 받습니다. 개발 PC의 `scripts/fetch_feedback.py`(기본)와 받은 편지함 훅 `scripts/check_inbox_hook.py`는 미완료 항목을 `OPEN`·`IN_PROGRESS`로 각각 조회해 최신순으로 합칩니다(Phase 103 — 예전에는 `OPEN`만 조회해 `IN_PROGRESS`로 바꾼 항목이 다시 보이지 않았음).
- **`PATCH /api/v1/feedback/{id}`** (`200 OK`): `{ "status": "OPEN|IN_PROGRESS|DONE" }` 상태 갱신 (`X-Inbox-Key`·`INBOX_ADMIN_USERNAMES` 운영자는 전체, 일반 JWT 사용자는 본인 작성분만 허용하며 타인 항목 시 `403 FORBIDDEN`, 없는 항목 `404 FEEDBACK_NOT_FOUND`)
- **`DELETE /api/v1/feedback/{id}`** (`204 No Content`): 작성자 본인 항목 삭제 (타인 요청 시 `403 FORBIDDEN`, 없는 항목 `404 FEEDBACK_NOT_FOUND`)

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2027-01-02 | Phase 272: 메뉴 평가·요리했어요·바꾸기 요청에 선택 칸 `expected_title` — 그 자리의 현재 제목과 다르면 409 `MENU_CHANGED`(아무것도 바꾸지 않음) | `server/src/routes/menu_preferences.rs`, `server/src/routes/menu_catalog.rs` |
| 2027-01-01 | Phase 270: `POST …/menu-recommendations/{id}/menus/{index}/replace`(한 자리를 요리 목록의 요리로 바꿈, 409 `MENU_REPLACE_LIMIT_REACHED`·`NO_REPLACEMENT`·`MENU_REPLACE_CONFLICT`), `GET …/menu-recommendations/candidates`, `POST …/menu-recommendations/from-catalog`(429 `CATALOG_DAILY_LIMIT_REACHED`). AI 를 부르지 않고 하루 AI 횟수를 쓰지 않음 | `server/src/routes/menu_catalog.rs` |
| 2027-01-01 | 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침 | (문서) |
| 2027-01-01 | Phase 264: 메뉴 추천 응답의 `nearby_mart_options`·`online_shopping_options` 는 항상 `[]`, `estimated_missing_cost_*` 는 항상 `null`, 상태의 `daiso_mcp_enabled` 는 `false`. 가구 응답의 `region_name`·`preferred_marts` 는 항상 `null`, `location-settings` 는 저장하지 않음 | `server/src/ai/schema.rs`, `server/src/routes/households.rs` |
| 2027-01-01 | Phase 262: 메뉴 추천 요청의 `region_override` 는 무시(받아들이고 읽지 않음), 응답의 `resolved_region` 은 항상 `대한민국`. `location-settings` 는 구버전 앱용으로 저장만 하고 쓰지 않음 | `server/src/ai/schema.rs`, `server/src/ai/agent.rs`, `server/src/routes/menu_recommendations.rs` |
| 2027-01-01 | Phase 260: 메뉴 추천 요청의 `latitude`·`longitude` 는 무시(어떤 값이든 받아들이고 읽지 않음). 구성원 목록 응답에서 `email` 제거. 사진 업로드는 `EXIF`·`XMP ` 조각이 있으면 400 `INVALID_MEDIA_FORMAT` | `server/src/ai/schema.rs`, `server/src/routes/households.rs`, `server/src/services/media.rs` |
| 2027-01-01 | Phase 257: 메뉴 추천 응답의 `resolved_region` 은 좌표 없는 지역 이름만(좌표만 보낸 요청은 `대한민국`). 예전 기록도 응답에서는 좌표를 떼어 돌려줌 | `server/src/routes/menu_recommendations.rs`, `server/src/ai/agent.rs` |
| 2026-12-25 | Phase 242: 운영자 전용 `GET /api/v1/diagnostics/menu-recommendations/{id}/trace`, `GET …/menu-recommendations/traces?limit=`(1–50) — 추천 실행 기록(숫자·코드만). 수신함 인증, 일반 사용자는 403. 앱용 응답은 변화 없음 | `server/src/routes/diagnostics/menu_trace.rs`, `server/src/ai/trace.rs` |
| 2026-12-25 | Phase 241: 오류 코드 `DB_BUSY`(503) — DB 문장·잠금 대기가 제한을 넘음, 잠시 후 다시 시도. 사진 업로드 본문이 25초 안에 오지 않으면 408 `REQUEST_TIMEOUT` | `server/src/error.rs`, `server/src/routes/media.rs` |
| 2026-12-25 | **Phase 226** — `POST …/items/{id}/consume`·`…/items/{id}/lots/{lot_id}/consume` 가 `Idempotency-Key` 를 지원(같은 키 재전송은 저장된 응답, 다른 본문은 `422 IDEMPOTENCY_KEY_REUSED`). `GET …/items/stats` 는 DB 집계로 바뀜(응답 변화 없음). 마이그레이션 `0021_add_activity_entity_ix` | `server/src/idempotency.rs`, `routes/items.rs`, `migrations/*/0021_add_activity_entity_ix.sql` |
| 2026-12-25 | **Phase 222** — `POST /households/join` 에 `409 HOUSEHOLD_MEMBER_LIMIT_REACHED`(가구당 구성원 30명) 추가. `clear-purchased` 는 지울 행을 id 순으로 잠근 뒤 삭제(응답 변화 없음) | `server/src/routes/households.rs`, `shopping_items.rs` |
| 2026-12-25 | **Phase 217** — `GET /households/{id}/activities` 에 `item_id` 쿼리(한 품목의 기록만) 추가 | `server/src/routes/activities.rs` |
| 2026-12-25 | **Phase 212** — `GET /households/{id}/items/stats` 응답에 `discarded_items`(폐기한 품목 `name`·`category`, 최대 30개) 추가 | `server/src/routes/items.rs` |
| 2026-12-24 | **Phase 191** — 끝난 품목(`CONSUMED`·`DISCARDED`)의 `PATCH /items/{id}`에서 `expiry_type`이 지금 값과 다르면 `409 ITEM_NOT_ACTIVE`(같은 값은 허용) | `server/src/routes/items.rs` |
| 2026-12-24 | **Phase 186** — `POST /menu-recommendations?async_mode=true`가 다른 가족의 진행 중 추천을 돌려줄 때 응답에 `shared_from_other_member: true`(그 밖에는 필드 없음) | `server/src/routes/menu_recommendations.rs` |
| 2026-12-22 | **Phase 168** — JSON 본문을 10초 안에 다 받지 못하면 `408 REQUEST_TIMEOUT`, 로그인 전 인증 경로는 동시 16개(`503 SERVER_BUSY`)·본문 16KB | `server/src/extract.rs`, `server/src/routes/auth.rs` |
| 2026-12-18 | **Phase 165** — 이름 키가 비는(공백뿐) 메뉴의 `PUT .../menus/{menu_index}/feedback`·`POST .../menus/{menu_index}/cooked`는 `422 MENU_TITLE_INVALID`(저장 안 함) | `server/src/routes/menu_preferences.rs`, `server/tests/phase165_menu_title_key.rs` |
| 2026-12-18 | **Phase 164** — `PUT /households/{household_id}/menu-recommendations/{recommendation_id}/menus/{menu_index}/feedback`(메뉴 평가 `LIKE`·`DISLIKE`·`null` 취소, 가구+메뉴 이름 키당 마지막 평가, 365일 보존), 추천 응답 메뉴 선택 필드 `feedback`, 별로예요·좋아요가 다음 추천 순서·프롬프트에 반영 | `server/src/routes/menu_preferences.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/ai/schema.rs` |
| 2026-12-18 | **Phase 157** — `POST /users/me/password` 재시도(지금 비밀번호가 틀려도 새 비밀번호와 같으면 `200`·실패로 안 셈, 둘 다 틀릴 때만 셈, 잠김은 먼저 `429`), 해시 경합 `409 PASSWORD_CHANGE_CONFLICT` 추가(전에는 `400 INVALID_CURRENT_PASSWORD`). `/auth/refresh`: 유예 밖 재사용 토큰의 후속 토큰이 상한·비밀번호 변경으로 폐기됐으면 전체 폐기 없이 `401 INVALID_REFRESH_TOKEN`. 서버 `reset-password` 명령도 `replaced_by_id = -1`로 폐기 | `server/src/routes/auth.rs`, `server/src/admin.rs`, `server/tests/phase157_auth_retry.rs` |
| 2026-12-18 | **Phase 156** — `POST /users/me/password`(지금 비밀번호 확인·로그인과 같은 실패 횟수 잠금, 가입 규칙 검사, `PASSWORD_UNCHANGED`·`INVALID_CURRENT_PASSWORD`(400)·`PASSWORD_NOT_SET`, 모든 리프레시 토큰 폐기 뒤 이 기기 토큰 새로 발급) 추가, 비밀번호 변경으로 폐기된 리프레시 토큰 재사용은 전체 폐기 없이 401. 앱이 구성원 `DELETE`·`PATCH .../members/{user_id}` 사용(권한 규칙 변경 없음) | `server/src/routes/auth.rs`, `server/tests/phase156_members_password.rs` |
| 2026-12-18 | **Phase 154** — `POST /households/{household_id}/items/{item_id}/restore`(다 먹었어요·폐기 되돌리기, 24시간 안·같은 가구, 마지막 끝냄 활동의 묶음 사용량으로 되살림, `409 ITEM_NOT_RESTORABLE`, 활동 `RESTORED`, `Idempotency-Key` 대상 추가), 품목 폐기 활동 상세에 버린 묶음 `lots[]`(`lot_id`·`quantity`) 추가, 앱이 `DELETE .../items/{item_id}` 사용 | `server/src/routes/items/restore.rs`, `server/src/routes/items.rs`, `server/src/idempotency.rs` |
| 2026-12-18 | **Phase 152** — 추천 응답(생성·단건·목록) 맨 뒤 선택 필드 `request_conditions` `{servings, max_cook_minutes(int\|null), fridge_only, prioritize_expiring}`(저장된 `request_context_json`에서 읽음, 읽지 못하면 생략), `요리했어요` 동시 첫 기록 고유 위반 → 기존 기록 `200 already_recorded` | `server/src/ai/schema.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/routes/menu_preferences.rs` |
| 2026-12-18 | **Phase 150** — 추천 결과 메뉴 선택 필드 `dish_type`(서버 계산 메뉴 종류), `available_ingredients[].insufficient`(선택, 양 부족일 때만 `true`), `reason_line` 끝 `양 부족 가능`, 요청 `max_cook_minutes`보다 분명히 긴 메뉴 제외 안내 `조리 시간이 긴 메뉴 N개를 뺐어요`, 위 두 메뉴 종류 다양성·자주 해 먹는 종류 동점 처리 | `server/src/ai/schema.rs`, `server/src/ai/menu_history.rs`, `server/src/ai/agent.rs`, `server/src/ai/ingredient_match.rs`, `server/src/ai/ingredient_rules.json` |
| 2026-12-18 | **Phase 148** — `usage_summary.route`(선택, 워커 결과의 실행 등급 `tier`·`reason`·`decided_by`·`escalated_from`·`price_lookup`, 생성·단건·목록·`/usage` `recent_runs`), `breakdown[].task_role`에 `DECISION` | `server/src/ai/schema.rs`, `server/src/routes/menu_recommendations.rs` |
| 2026-12-18 | **Phase 145** — `GET/PUT /households/{household_id}/menu-preferences`(가구 못 먹는 재료, 20개·50자), `POST .../menu-recommendations/{recommendation_id}/menus/{menu_index}/cooked`(요리했어요 기록, 같은 날 같은 메뉴는 `200 already_recorded`, `Idempotency-Key` 대상), 추천 결과 메뉴 선택 필드 `reason_line`(서버 계산, 40자), 최근 메뉴 반복 회피 정렬·못 먹는 재료 메뉴 제외 안내 | `server/src/routes/menu_preferences.rs`, `server/src/ai/menu_history.rs`, `server/src/ai/schema.rs`, `server/src/idempotency.rs` |
| 2026-12-18 | **Phase 142** — AI 메뉴 추천 결과 메뉴에 선택 필드 `expiring_used_count`(서버 계산, 이전 결과에는 없음), `used_expiring_items` 서버 재계산(D-3 이내 실제 매칭 품목), 임박 재료 활용 점수 정렬, 냉장고에 있는 부족 재료는 보유로 옮기고 비용 합계 재계산, 기한 지난 재료 제외 안내(`fallback_notice`), 기본 양념 16종 | `server/src/ai/agent.rs`, `server/src/ai/schema.rs`, `server/src/ai/ingredient_match.rs` |
| 2026-12-15 | **Phase 137** — 생성 요청 중복 방지 키 `Idempotency-Key`(품목 등록·묶음 추가·묶음 일부 개봉·장보기 추가·장소 추가, 같은 키 재요청은 처음 응답 + `Idempotent-Replayed: true`), 새 오류 코드 `409 IDEMPOTENCY_IN_PROGRESS`·`422 IDEMPOTENCY_KEY_REUSED`, 잘못된 키 `422`. AI 추천 비동기 요청은 5분 안의 진행 중 작업을 재사용(`AI-Job-Reused: true`, 한도 다시 차감 안 함) | `server/src/idempotency.rs`, `server/src/lib.rs`, `server/src/routes/menu_recommendations.rs` |
| 2026-12-15 | **Phase 136** — 품목 `PATCH`에 `quantity_delta`(지금 수량에 차이 적용, `quantity`와 함께면 `422`, 결과 0 이하 `422 INVALID_QUANTITY_DELTA`), 끝난 품목의 수량·기한 변경 `409 ITEM_NOT_ACTIVE`(이름·메모·카테고리·장소·사진은 허용), 위치 설정 `partial: true` 부분 수정(없으면 이전 동작) | `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/households.rs` |
| 2026-12-15 | **Phase 135** — `MEDIA_QUOTA_EXCEEDED` 사진 수는 사용 중(`ACTIVE`) 품목만 셈(끝난 품목 사진 제외) | `server/src/services/media.rs` |
| 2026-12-15 | **Phase 129** — 새 오류 코드 `409 MEDIA_UPLOAD_LIMIT_REACHED`(가구당 미사용 업로드 키 상한)·`409 MEDIA_QUOTA_EXCEEDED`(가구당 사진 있는 품목 상한)·`503 SERVER_BUSY`(앱 전체 동시 요청 상한, `/health` 제외). `photo-upload-url` IP당 분당 20회. `/health` DB 확인 5초 캐시(응답 동일). 사용자당 살아 있는 리프레시 토큰 20개(넘으면 오래된 것 폐기, 그 토큰 재사용은 `401`만) | `server/src/routes/items.rs`, `server/src/services/media.rs`, `server/src/lib.rs`, `server/src/routes/health.rs`, `server/src/routes/auth.rs` |
| 2026-12-15 | **Phase 128** — 남용 방지 상한: 장소 가구당 200개 `409 LOCATION_LIMIT_REACHED`·깊이 5단계 `409 LOCATION_DEPTH_LIMIT`(생성·상위 변경·삭제 `move`, 상한 전 데이터는 더 깊어질 때만), `ACTIVE` 품목 가구당 2000개 `409 ITEM_LIMIT_REACHED`(등록·`냉장고에 넣기`·되살리는 묶음 추가·합치기), `ACTIVE` 묶음 품목당 50개 `409 LOT_LIMIT_REACHED`(묶음 추가·합치기·일부 개봉), 카테고리 가구당 100개(기본 포함) `409 CATEGORY_LIMIT_REACHED`, 활성 초대 코드 가구당 10개(넘으면 가장 오래된 코드 폐기), 끝난 상태 품목 목록 최근 500개 | `server/src/routes/locations.rs`, `server/src/services/locations.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/categories.rs`, `server/src/routes/households.rs`, `server/src/services/household_lock.rs` |
| 2026-12-15 | **Phase 122** — 문서를 코드와 맞춤(API 변경 없음): 공통 오류 예시·동기 AI 오류 `details`를 `stage`·`elapsed_ms`로(작업 마감 `AI_TIMEOUT`은 빈 `details`), 한 줄 필드 제어 문자 규칙에서 부족 재료 이름 제외·Phase 116 공백 치환 안내, `move-to-inventory` `items` 1~50개(`too_short`·`too_long`), `AI_RATE_LIMITED` 판정(문구 `ratelimit`·`quota` 또는 HTTP 상태 `429`), 추천 생성 행에 `422 NO_MENU_FOUND`, 빠진 오류 코드 `404 MENU_RECOMMENDATION_NOT_FOUND`·`401 INVALID_INBOX_KEY`·`500 CATEGORY_CODE_GENERATION_FAILED`와 묶음 오류 코드 안내, 변경 이력 표에 붙은 목록 줄 정리 | `server/src/routes/menu_recommendations.rs`, `server/src/ai/agent.rs`, `server/src/ai/schema.rs`, `server/src/routes/shopping_items.rs`, `server/src/auth.rs`, `server/src/services/categories.rs` |
| 2026-12-15 | **Phase 119** — 동기 AI 실패 응답 `details`에서 `hint`·`error_type`·`model` 제거(`stage`·`elapsed_ms`만, `AI_NOT_CONFIGURED`는 `stage`만). 원문은 가려서 서버 로그에만 | `server/src/routes/menu_recommendations.rs`, `server/src/ai/agent.rs` |
| 2026-12-15 | **Phase 118** — 반올림한 소비량 0인 소비(품목·묶음)는 활동·메모·`updated_at`을 바꾸지 않고 현재 상태 `200` 반환, 묶음 여러 개 품목의 `PATCH` 수량 감소 이력(`UPDATED`/`MOVED`)에 차감한 묶음 `lots`, 일부 개봉 시 원래 묶음 `initial_quantity`도 줄임, 장보기 합치기 합계 상한 오류 위치 `["body","items",i,"quantity"]`, `/items/stats` 집계 기준(품목의 마지막 처리·`COALESCE(finished_at, updated_at)`, 묶음 일부 처리 미반영) 명시 | `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `docs/03-features/06-item-lots.md` |
| 2026-12-15 | **Phase 116** — AI 추천 부족 재료 장보기 추가(`add-to-shopping`)의 부족 재료 이름은 제어 문자(줄바꿈·탭 포함)를 거절하지 않고 공백으로 바꿔 저장(직접 입력 장보기 이름은 그대로 `422`) | `server/src/ai/schema.rs` |
| 2026-12-15 | **Phase 115** — 일반 요청의 최종 메뉴 0건을 `422 NO_MENU_FOUND`로 실패 처리(냉장고 전용 `NO_FRIDGE_ONLY_MENU_FOUND`와 같은 규칙: `FAILED` 기록·일일 한도 미차감·사용량 기록, 비동기는 `FAILED`), 저장 직전 검사도 메뉴 0건 거절 | `server/src/ai/agent.rs` |
| 2026-12-15 | **Phase 112** — `AI_RATE_LIMITED`는 오류 문구의 `ratelimit`·`quota`나 HTTP 상태 `429`로 판정(문구에 `429`가 들어 있는 것만으로는 판정하지 않음) | `server/src/ai/agent.rs` |
| 2026-12-15 | **Phase 111** — `ACCOUNT_LOCKED`에 남은 잠금 시간(문구의 분, `details.retry_after_seconds`) | `server/src/routes/auth.rs` |
| 2026-12-15 | **Phase 109·108(서버)** — 입력 검증 규칙(1절)에 텍스트 정규화(형식 문자 제거·NFC·공백 제거, 정규화한 값으로 길이·중복·검색), 한 줄 필드 제어 문자 `422 string_pattern_mismatch`(여러 줄 필드는 줄바꿈·탭 허용, 진단은 지움), 날짜 `1900-01-01~9999-12-31`(`greater_than_equal`/`less_than_equal`), 카테고리 이름 대소문자 무시 중복, AI 부족 재료 장보기 추가 수량 공통 규칙(`greater_than`/`less_than_equal`), 공백뿐인 선택 필드 `null`·묶음 메모 공백 제거 뒤 길이, 사진 업로드 주소 크기 한도를 설정 값으로 검사 추가 | `server/src/text.rs`, `server/src/routes/items/common.rs`, `server/src/routes/diagnostics/pyval.rs`, `server/src/routes/auth/fields.rs`, `server/src/ai/schema.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/categories.rs`, `server/src/routes/feedback.rs`, `server/src/routes/diagnostics/mod.rs` |
| 2026-12-15 | **Phase 104** — `/usage`의 `resets_at`은 설정되고 한도가 있는 버킷만 보고 계산(설정 안 된 OpenAI 버킷의 UTC 자정이 Gemini 초기화보다 앞서 보이던 문제) | `server/src/routes/menu_recommendations.rs` |
| 2026-12-15 | **Phase 103** — `GET /feedback`의 `status`는 한 값만 받음을 명시, CLI·받은 편지함 훅은 `OPEN`·`IN_PROGRESS`를 따로 조회해 합침(서버 변경 없음) | `scripts/fetch_feedback.py`, `scripts/check_inbox_hook.py` |
| 2026-12-15 | **Phase 99** — 코드와 맞춤: 메뉴 추천 하루 횟수 1회 → `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD`(기본 3회, `0` 무제한), 인증 공통 오류(`401 USER_NOT_FOUND` 등), 가입·로그인 `503 AUTH_BUSY`·`400 INVALID_NICKNAME`·`400 INVALID_PASSWORD`, 갱신 `401 INVALID_REFRESH_TOKEN`·`404 USER_NOT_FOUND`, 로그아웃 본문·`403`, 장소 `PARENT_LOCATION_NOT_FOUND`·`LOCATION_CYCLE_DETECTED`·`MOVE_TARGET_REQUIRED`·`INVALID_MOVE_TARGET`, 카테고리 `CATEGORY_NOT_FOUND`·`INVALID_MOVE_TARGET`, 품목·장보기 `400 INVALID_CATEGORY`, AI 호출 오류 코드 표(동기 HTTP·비동기 `error_code`), `404 RELEASE_NOT_FOUND`·최신 버전 응답 `min_android_version_code`, 진단 본문 32,768자 자름·`400 EMPTY_DIAGNOSTIC_REPORT`, 의견 `400 INVALID_FEEDBACK`·`404 FEEDBACK_NOT_FOUND`, 냉장고로 옮기기 `location_id` 필수, `GET /media/upload/{key}` 호환 경로(실제로는 항상 `400 INVALID_MEDIA_KEY`), 장소 목록 `format` 기본 `tree`(API 변경 없음) | `server/src/auth.rs`, `server/src/routes/auth.rs`, `server/src/routes/locations.rs`, `server/src/routes/categories.rs`, `server/src/services/categories.rs`, `server/src/ai/agent.rs`, `server/src/routes/menu_recommendations.rs`, `server/src/routes/releases.rs`, `server/src/routes/diagnostics/mod.rs`, `server/src/routes/feedback.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/media.rs` |
| 2026-12-15 | **Phase 91** — 모든 문자열 NUL 문자 `422 string_pattern_mismatch`, 가구 생성·참여 사용자당 20개 상한 `409 HOUSEHOLD_LIMIT_REACHED`, 장보기 추가 가구당 500개 상한 `409 SHOPPING_LIMIT_REACHED`, 참여 시 잠금 뒤 초대 재확인(`404`·만료), 장보기 수정 최신 값 유지·삭제 `404`·기록 한 번 | `server/src/extract.rs`, `server/src/routes/households.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/menu_recommendations.rs` |
| 2026-12-15 | **Phase 86** — 보관 장소 생성 `sort_order` 기본값(마지막 + 1), `cascade` 삭제의 소비·폐기 기록 보존, 마지막 장소 삭제 `409 LAST_LOCATION` | `server/src/routes/locations.rs` |
| 2026-12-15 | **Phase 85** — 메뉴 추천 단건·목록 조회도 5분 넘은 `RUNNING`을 `FAILED`(`AI_JOB_STALE`)로 정리, 서버 시작 때 남은 작업 정리, 실패 작업 `error_message`에 제공자 오류 원문 미포함 | `server/src/routes/menu_recommendations.rs`, `server/src/main.rs` |
| 2026-12-15 | **Phase 83** — 사진 업로드 본문 읽기 오류 `400 MEDIA_UPLOAD_INCOMPLETE`(크기 초과만 `413`), 사진 저장 임시 파일→이름 바꾸기, 월별 통계 오래된 달 `500` 수정 | `server/src/routes/media.rs`, `server/src/services/media.rs`, `server/src/routes/items.rs` |
| 2026-12-15 | Phase 82 — 앱 동작 메모: 진단 리포트 전송 성공 시 보낸 기록 삭제, 의견 보내기는 성공했을 때만 입력란 비움(API 변경 없음) | `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/FeatureRequestSheet.kt`, `android/app/src/main/java/com/fridge/manager/core/diagnostics/DiagnosticLogStore.kt` |
| 2026-12-15 | **Phase 81** — 점검 모드 `503 MAINTENANCE`(`/health`·`/releases/*` 제외), `/health` 최신 버전 검사 일치, 구성원 내보내기 때 가구 초대 코드 삭제(이후 그 코드로 참여하면 `404 INVALID_INVITE_CODE`) | `server/src/lib.rs`, `server/src/routes/health.rs`, `server/src/routes/households.rs` |
| 2026-12-14 | **Phase 62** — 사진 키 발급 기록(`media_uploads`), `PUT /media/upload/{key}` 새 오류(`404 MEDIA_KEY_NOT_ISSUED`·`403 FORBIDDEN`(발급자 아님)·`409 MEDIA_ALREADY_UPLOADED`·`410 MEDIA_UPLOAD_EXPIRED`), 품목 등록·수정 사진 키 오류(`400 MEDIA_KEY_NOT_ISSUED`·`400 MEDIA_NOT_UPLOADED`·`409 MEDIA_KEY_ALREADY_USED`, 종류 불일치 `400 INVALID_MEDIA_KEY`), 연결 전 같은 사용자 재업로드 허용, 미사용 키 24시간 뒤 정리, 사진 정리 경합 보호 | `server/src/routes/media.rs`, `server/src/routes/items.rs`, `server/src/services/media.rs` |
| 2026-12-14 | Phase 59 잠금 방식을 가구 단위 advisory lock(`Members` 범위)으로 변경(`households` 행 `FOR UPDATE`는 가구를 참조하는 다른 쓰기까지 막음). | `server/src/routes/households.rs` |
| 2026-12-14 | Phase 60 — 보관 장소 `restrict` 삭제와 품목 등록 동시 요청 결과(`409 LOCATION_NOT_EMPTY` 또는 품목 쪽 `404 LOCATION_NOT_FOUND`), 카테고리 동시 생성 `409 CATEGORY_NAME_DUPLICATE`·유니크 위반 `409 CATEGORY_CONFLICT`, 변경 없는 `PATCH`(보관 장소·카테고리·장보기)는 활동 기록 없음 명시 | `server/src/routes/locations.rs`, `server/src/routes/categories.rs`, `server/src/routes/items.rs`, `server/src/routes/shopping_items.rs`, `docs/02-architecture/04-api-spec.md` |
| 2026-12-14 | Phase 59 — 소유자 넘기기 `PATCH /households/{id}/members/{user_id}`(`{"role":"OWNER"}`, `400 CANNOT_TRANSFER_TO_SELF`, 활동 `OWNER_TRANSFERRED`) 추가, 마지막 구성원 탈퇴 시 초대 코드 삭제, 참여 오류 코드 정리와 `409 HOUSEHOLD_HAS_NO_OWNER` 추가, 가구 행 잠금 설명 | `server/src/routes/households.rs`, `docs/02-architecture/04-api-spec.md` |
| 2026-12-14 | Phase 56 — `POST /menu-recommendations` 오류 표에 작업 전체 제한 시간 초과 `504 AI_TIMEOUT`, 정리된 작업의 늦은 결과 `504 AI_JOB_STALE` 추가(둘 다 일일 한도 미차감) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-14 | Phase 54 누락 엔드포인트 보완 — `GET /households/{id}/items/stats`(쿼리·응답·오류, 통계 기준 시각 `finished_at`), `POST /auth/dev-login`(개발 전용, 운영 기동 차단), `PUT /media/upload/{key}`·`GET /media/{key}`(2.5.1절, 상한·오류 코드). 입력 검증 규칙에 소비 `amount`·개봉 분할 `quantity` 추가 | `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/auth.rs`, `server/src/routes/media.rs`, `server/src/services/media.rs`, `docs/02-architecture/04-api-spec.md` |
| 2026-12-14 | Phase 50 입력 검증 규칙(1절) 추가 — 수량 반올림 후 `> 0`·`<= 99,999,999.99`와 묶음 합계 상한(품목·장보기·묶음 공통), `sort_order` `INTEGER` 범위, 품목 검색어 `q` 100자 상한·`LIKE` 와일드카드 글자 그대로 검색. 모두 `422`(이전에는 PostgreSQL에서 `500` 또는 잘못된 저장). 로그인 잠금 만료 후 첫 실패를 1회로 다시 세도록 설명 보완 | `server/src/routes/items/common.rs`, `server/src/routes/items.rs`, `server/src/routes/items/lots.rs`, `server/src/routes/shopping_items.rs`, `server/src/routes/locations.rs`, `server/src/routes/categories.rs`, `server/src/routes/auth.rs`, `docs/02-architecture/04-api-spec.md` |
| 2026-12-09 | Phase 26 `/status` `pipeline_mode` 실효값 설명 추가(`deepagents`는 `PY_AI_WORKER_URL` 설정 시에만, 미설정 시 `fast`) — 경로·필드·타입 변경 없음 | `server/src/routes/menu_recommendations.rs`, `docs/02-architecture/04-api-spec.md` |
| 2026-12-09 | Phase 25 백엔드 Rust(Axum + SQLx) 전환 — REST 계약(경로·JSON 필드·에러 코드·상태 코드)은 변경 없음. 요청 검증 `422` 설명에서 FastAPI 의존 표현 제거. 차등 비교로 확인된 허용 차이(느슨한 타입 입력 `422`, 인증 누락 시 `401` 우선, 끝 슬래시 리다이렉트 없음, 미디어 `Range` 미지원 등)는 [테스팅 전략 2.6절](../04-guides/03-testing-strategy.md#26-fastapi--rust-차등-비교-하네스-scriptsparity_checkpy) 참고 | `server/src/routes/`, `docs/02-architecture/04-api-spec.md` |
| 2026-12-08 | Phase 24 구현 완료 반영 — `provider_preference` 생략/`null` 시 `AI_ROUTING_STRATEGY` 적용, `RUNNING` 자리표시 `model_name`=`openai_bulk` 모델(점검 중 수정), 서버↔Android 계약(`/status` 확장, `/usage` 전체 키, `usage_summary`, `AiQuotaBucketStatus`, `429 AI_FREE_QUOTA_EXHAUSTED` `details`) 일치 확인 | `docs/02-architecture/04-api-spec.md`, `server/app/schemas/menu_recommendation.py`, `server/app/api/routers/menu_recommendations.py` |
| 2026-12-08 | Phase 24 Gemini 기본 모델 `gemini-3.8-flash` 변경(예시 JSON 갱신) 및 `GEMINI_FALLBACK_MODELS` 폴백 사용량의 `gemini_free` 버킷 합산 규칙 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-12-08 | Phase 24 멀티 LLM 티어드 라우팅·무료 한도 관리 — 요청 `provider_preference`, 응답 `usage_summary`(`total_tokens`, `input_tokens`, `output_tokens`, `search_calls`, `models_used`, `breakdown`), `AiQuotaBucketStatus` 스키마, `GET /menu-recommendations/status` 확장(`quotas`, `routing_strategy`, `strict_free_tier_guard`, `active_providers`), 신규 `GET /menu-recommendations/usage`, 에러 코드 `429 AI_FREE_QUOTA_EXHAUSTED`(한도 미차감) 및 검사 순서 명세 추가 | `docs/02-architecture/04-api-spec.md` |
| 2026-12-08 | Phase 23 구현 완료 반영 — 에러 검증 순서·비동기 `NO_FRIDGE_ONLY_MENU_FOUND` 전달 방식·스키마 검증 `422` 형식·`RUNNING`/`FAILED` 레코드 공통 필드·필드 길이 상한 확정 (서버↔Android 계약 점검 완료) | `docs/02-architecture/04-api-spec.md`, `server/app/api/routers/menu_recommendations.py`, `server/app/schemas/menu_recommendation.py` |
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
| 2026-12-09 | AI 메뉴 추천 가구당 일일 한도 기본값 `1` → `3`(`AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD`), `/status` 예시 갱신 (Phase 29) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-09 | `PATCH /items/{id}` 사진 교체(`detail_image_key`·`thumb_image_key`)·삭제(`clear_images`) 필드를 엔드포인트 표에 명시 (기존 서버 동작, Phase 32 Android 사용) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-10 | **Phase 38** `move-to-inventory` 행 추가(Phase 16 이후 표에서 빠져 있던 것) 및 `merge_into_item_id`·`merged_item_ids`·`409 MERGE_UNIT_MISMATCH` | `docs/02-architecture/04-api-spec.md` |
| 2026-12-10 | **Phase 36 품목 묶음(로트) API** — `/items/{id}/lots` 추가·수정·소비·개봉(분할)·폐기, `ItemResponse.lots`/`lot_count`, 품목 생성 `lots[]`, 품목 소비 `lot_id`·FIFO 분배, `409 ITEM_HAS_MULTIPLE_LOTS`/`LOT_NOT_ACTIVE`/`LOT_ALREADY_OPENED` | `docs/02-architecture/04-api-spec.md`, `docs/03-features/06-item-lots.md` |
| 2026-12-14 | **Phase 51** `move-to-inventory` 동시 중복 입고 시 `409 SHOPPING_ITEM_ALREADY_MOVED`, `/auth/register` 최대 인원 동시 가입 보장 명시 | `docs/02-architecture/04-api-spec.md`, `server/src/routes/shopping_items.rs`, `server/src/routes/auth.rs` |
| 2026-12-14 | 인증 엔드포인트 요청 제한 초과 응답 코드를 실제 서버와 맞춤(`429 TOO_MANY_REQUESTS` → `429 RATE_LIMITED`). 코드 변경 없음 (Phase 122에서 표 행 끝에 붙어 있던 목록 줄을 별도 행으로 정리) | `docs/02-architecture/04-api-spec.md` |
| 2026-12-15 | Phase 71 — 진단 리포트·기능 제안 사용자별 하루 작성 제한(`429 DAILY_SUBMISSION_LIMIT`) | `server/src/services/diagnostics.rs` |
| 2026-12-15 | Phase 73 — `POST .../add-to-shopping`이 아직 사지 않은 같은 이름·요청 안 중복을 건너뛰고 응답에 `skipped_names` 추가 | `server/src/routes/menu_recommendations.rs`, `server/src/ai/schema.rs` |
| 2026-12-15 | Phase 76 — `POST /auth/refresh` 회전 응답 유실 후 유예 시간 안 재시도는 새 토큰 재발급 | `server/src/routes/auth.rs` |
| 2026-12-15 | Phase 78 — 끝난 품목 소비·폐기·묶음 변경 `409 ITEM_NOT_ACTIVE`, `expiry_type: NONE` 품목 기한 입력(묶음 없는 등록·`PATCH`) `422`, 수량 반올림 후 저장·비교 | `server/src/routes/items.rs`, `server/src/routes/items/lots.rs` |
| 2026-12-15 | Phase 80 — 장소 `icon` 지우기, `restrict` 삭제는 진행 중 품목만 막음(끝난 품목은 옮김), `냉장고에 넣기` 기한 규칙·합치기 항목 장소 미검사, `ETC`를 지운 가구의 기본 카테고리는 첫 카테고리 | `server/src/routes/locations.rs`, `server/src/routes/shopping_items.rs`, `server/src/services/categories.rs`, `server/src/routes/items.rs` |
