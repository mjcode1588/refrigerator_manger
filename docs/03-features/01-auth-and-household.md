# 01. 인증 및 가족/동거인 공동 관리 명세

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-22  
> **관련 문서**: [DB ERD](../02-architecture/03-database-erd.md), [REST API 명세](../02-architecture/04-api-spec.md)

---

## 1. 가족 전용 자체 인증 (아이디·비밀번호 + 등록코드) 및 JWT

### 1.1 지원 인증 방식 및 보안 정책
- **가족 전용 자체 인증**: 외부 소셜 로그인(Kakao/Google)을 사용하지 않고, 부부 2인 전용 백엔드 자체 인증(`POST /api/v1/auth/register`, `POST /api/v1/auth/login`)만 지원합니다. (로컬 개발·테스트용 체험 로그인 `/auth/dev-login`은 `ALLOW_DEV_LOGIN=true`일 때만 동작하며, 운영 환경에서는 기동 시 차단됩니다.)
- **가족 등록코드 가입 (`POST /api/v1/auth/register`)**:
  - 입력 필드: `username`(영문·숫자·`_`·`-`, 3~32자, 소문자 정규화 저장), `password`(8~128자, 공백만 입력 불가), `nickname`(1~100자), `registration_code`(서버 `.env`의 `FAMILY_REGISTRATION_CODE`와 상수시간 비교 `hmac.compare_digest`).
  - `FAMILY_REGISTRATION_CODE`가 비어 있으면 신규 가입을 비활성화(`403 REGISTRATION_DISABLED`)합니다. 운영에서 공개 저장소에 적혔던 예시 값을 쓰는 경우도 같습니다(Phase 166, 기동은 하고 로그에 경고).
  - 등록된 비밀번호 계정(`users.username IS NOT NULL`) 수가 `MAX_REGISTERED_USERS`(기본 `2`명)에 도달하면 이후 모든 신규 가입 요청을 자동 차단(`403 REGISTRATION_CLOSED`)하여 외부 제3자의 가입을 원천 봉쇄합니다.
  - 동일 `username` 중복 가입 시 `409 USERNAME_ALREADY_EXISTS`를 반환합니다.
- **아이디·비밀번호 로그인 (`POST /api/v1/auth/login`)**:
  - `hashlib.scrypt`(N=16384, r=8, p=1, 16B 솔트, 32B 다이제스트)로 비밀번호를 해싱·검증하며, `hmac.compare_digest`로 상수시간 비교를 수행합니다.
  - 존재하지 않는 아이디로 로그인 시도 시에도 더미 scrypt 검증을 수행하여 계정 존재 유무를 응답 시간으로 유추하는 타이밍 공격을 방지합니다.
  - **계정 잠금 (Brute-Force 방어)**: 연속 `AUTH_MAX_FAILED_ATTEMPTS`(기본 `5`회) 로그인 실패 시 해당 계정을 `AUTH_LOCKOUT_MINUTES`(기본 `15`분) 동안 잠그고 `429 ACCOUNT_LOCKED`를 반환합니다. 로그인 성공 시 실패 카운터(`failed_login_attempts`)와 잠금 시각(`locked_until`)을 즉시 초기화합니다. 잠금이 끝난 뒤의 첫 실패는 1회부터 다시 세며(Phase 50), 이 판단과 증가는 한 문장 `UPDATE … CASE`로 현재 행 값에 대해 처리해 동시에 틀린 여러 요청도 모두 셉니다(Phase 63). Phase 90부터는 비밀번호를 검사하기 **전에** 이번 시도를 먼저 셉니다: 잠기지 않은 행만 한 문장으로 갱신하므로, 동시에 몰린 시도도 상한까지만 검사되고 나머지와 잠긴 뒤 도착한 맞는 비밀번호는 `429 ACCOUNT_LOCKED`입니다. 비밀번호가 맞으면 센 횟수와 잠금을 함께 지웁니다. **남은 잠금 시간 (Phase 111)**: `ACCOUNT_LOCKED` 문구는 남은 시간을 분으로 보여 주고(올림, 최소 1분 — 예: `로그인 시도가 너무 많습니다. 3분 후 다시 시도해 주세요.`), `details.retry_after_seconds`에 남은 초(최소 1)를 담습니다(`server/src/routes/auth.rs` `account_locked_error`).
  - **해시 동시 실행 상한 (Phase 90)**: scrypt 한 번에 약 16MiB를 쓰므로 가입·로그인의 해시·검증은 공용 세마포어(`AUTH_HASH_MAX_CONCURRENCY`, 기본 `2`)로 동시에 도는 수를 묶습니다. 로그인은 차례를 먼저 얻은 뒤 시도를 세므로 차례를 못 얻은 요청은 실패 횟수에 들어가지 않습니다(Phase 98). 5초 안에 차례가 오지 않으면 `503 AUTH_BUSY`("로그인 요청이 많아 잠시 처리할 수 없습니다…")입니다. 몰린 로그인 요청만으로 256MiB 컨테이너가 메모리 부족으로 재시작되던 위험을 막습니다.
  - **비밀번호 재설정 명령 (Phase 154)**: 앱에는 비밀번호 찾기가 없고 가입은 상한이 있으므로, 서버 관리자가 `fridge-server reset-password <아이디>`(새 비밀번호는 표준 입력 한 줄)로 바꿉니다. 가입과 같은 규칙·해시, 실패 횟수·잠금 해제, 그 사용자의 리프레시 토큰 모두 폐기(Phase 157: 비밀번호 변경과 같은 `replaced_by_id = -1` 표시 — 옛 기기가 나중에 갱신해도 재설정 뒤 로그인한 기기까지 끊지 않고 `401`만). 사용법은 [백엔드 설정 6.9절](../04-guides/01-backend-setup.md).
  - **앱에서 비밀번호 바꾸기 (Phase 156)**: 로그인한 사용자가 설정 → `계정` → `비밀번호 바꾸기`에서 직접 바꿉니다(`POST /api/v1/users/me/password`, 아래 1.3절).
  - **토큰 갱신 다시 시도 (Phase 154, Android)**: 갱신 요청이 네트워크 오류(`IOException`)로 끝나면(서버는 처리했는데 응답만 사라졌을 수 있음) 같은 리프레시 토큰으로 0.3초·1초 뒤 최대 2번 바로 다시 보냅니다. 서버의 회전 유예 120초 안에 들어가 새 토큰을 받으므로, 다음 갱신 때 옛 토큰 재사용으로 모든 기기 세션이 끊기는 일을 막습니다. 서버 응답(`401`·`403`·`5xx`)은 다시 보내지 않습니다(`TokenRefresher`).
  - **가입 마감 확인 순서 (Phase 90)**: 가입이 마감되면 등록코드가 틀려도 `403 REGISTRATION_CLOSED`로 답해 마감 뒤에는 코드가 맞는지 드러내지 않습니다.
- **최초 등록 후 가구 참여**: 첫 번째 가족 구성원이 로그인 후 **새 우리집 만들기**로 가구를 생성하고 초대 코드를 발급하면, 두 번째 구성원이 로그인 후 **초대 코드로 참여하기**로 합류합니다.

### 1.1.2 로그인 진행 시 백엔드 서버 연결 확인 (`/health`)
- 로그인 화면에 서버 내부 상태(`db_provider` 등)를 직접 노출하지 않습니다.
- 사용자가 로그인 또는 가족 등록을 진행하면 로딩 스피너(`"서버에 연결 중입니다..."`)를 표시하고 버튼을 비활성화(중복 클릭 방지)한 뒤 `GET /api/v1/health`로 백엔드 연결 가능 여부를 먼저 확인합니다.
  - **짧은 타임아웃**: `/health` 확인 요청은 **4초 타임아웃**을 적용해 서버 미응답 시 빠르게 안내합니다.
  - **점검 모드 및 최소 앱 버전 확인**: `/health` 응답의 `maintenance`, `maintenance_message`, `min_android_version_code`를 확인하여 서버 점검 중이거나 필수 업데이트가 필요한 경우 로그인 진입을 차단하고 안내 메시지를 표시합니다. **Phase 81**: 서버도 점검 모드(`MAINTENANCE_MODE=true`)에서는 `/health`·`/releases/*` 외의 API 요청을 `503 MAINTENANCE`(메시지는 `MAINTENANCE_MESSAGE`)로 거절해 오래된 앱이나 직접 호출도 막습니다. `latest_android_version_code`는 `/releases/android/latest`가 실제로 내려줄 수 있는(안전한 파일 이름, APK 파일 있음) 버전만 알립니다.
- 서버가 정상(`healthy`) 응답하면 백엔드 인증 및 가구 목록 조회를 완료한 뒤 홈 화면으로 진입하며, 연결 실패 시 내부 상세 정보 대신 사용자 친화적 안내(`"서버에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."`)를 표시합니다.
- **재방문 사용자 오프라인 우선 진입**: 이미 토큰과 가구 ID가 저장된 사용자는 앱 실행 시 로컬 Room DB 데이터를 즉시 홈 화면에 표시하고, 백그라운드에서 조용히 서버 동기화를 수행합니다(네트워크 실패 시 기존 로컬 데이터 유지).
  - **저장된 목록 보기 (Phase 84)**: 앱 시작 연결 화면은 `/health`가 성공해야 넘어가 위 정책과 달리 오프라인·점검 중에는 저장된 목록을 볼 수 없었습니다. 이제 토큰과 가구 ID가 있고 실패 원인이 강제 업데이트가 아니면 연결 화면에 `저장된 목록 보기`를 두고, 누르면 기기(Room)에 저장된 목록으로 메인 화면에 들어갑니다. 이 동안 화면 위에 연결 상태 배너(점검 중이면 점검 안내 문구, 아니면 실패 원인 + `저장된 목록만 볼 수 있어요`)와 `다시 시도`를 보여 주며, 당겨서 새로고침도 먼저 서버 연결을 다시 확인합니다. 연결 확인이 성공하면 배너가 사라지고 평소처럼 동기화하며, 강제 업데이트가 필요하다고 확인되면 연결 화면으로 돌아가 계속 막습니다. 로그아웃하면 이 상태도 풀립니다.
  - **연결 화면 자동 재시도 (Phase 84)**: 연결이 끊겼다가 돌아올 때 다시 확인하는 조건(Phase 47: 보내지 못한 장보기 체크·동기화 실패 표시)에 연결 화면 실패 상태와 `저장된 목록 보기` 중을 더해, 네트워크가 돌아오면 `다시 연결하기`를 누르지 않아도 서버 연결을 다시 확인합니다(`ReconnectPendingWork`).

### 1.2 토큰 및 세션 보안 정책
| 항목 | 정책 |
|---|---|
| **Access Token** | JWT (HS256, `JWT_ALGORITHM`으로 HS384·HS512 선택 가능), 유효기간 **30분**, Payload에 `sub`(user_id), `exp`, `iat` 포함 |
| **Refresh Token** | 암호학적 난수 문자열, 유효기간 **30일**, DB `REFRESH_TOKENS`에 SHA-256 해시 저장 |
| **Token Rotation & 탈취 감지** | `/auth/refresh` 호출 시 원자적으로 기존 Refresh Token을 폐기(`revoked_at`)한 뒤 새 토큰 쌍 발급. **이미 폐기된 Refresh Token이 재사용될 경우 토큰 탈취로 간주하여 해당 사용자의 모든 활성 Refresh Token을 즉시 일괄 폐기(Reuse Detection)**. PostgreSQL에서는 회전·재사용 처리가 사용자 단위 advisory lock을 먼저 잡아, 동시에 진행 중인 회전이 발급한 새 토큰도 일괄 폐기에 포함된다(Phase 65). **Phase 76 응답 유실 재시도**: 회전으로 폐기된 토큰을 `AUTH_REFRESH_REUSE_GRACE_SECONDS`(기본 120초) 안에 다시 보내고 그 후속 토큰(`replaced_by_id`)이 아직 살아 있으면, 앱이 회전 응답을 받지 못한 것으로 보고 새 토큰 쌍을 한 번 더 발급(후속 토큰은 유지). 후속 토큰을 이미 썼거나 폐기된 경우는 유예 안이면 `401`만, 유예가 지났거나 로그아웃으로 폐기된 토큰의 유예 밖 재사용은 전체 폐기. **Phase 157**: 유예 밖이라도 후속 토큰이 상한 초과(`replaced_by_id = 0`)·비밀번호 변경/재설정(`-1`)으로 폐기됐으면 탈취 신호가 아니므로 `401`만(후속 토큰이 살아 있거나 정상 회전·로그아웃으로 폐기됐으면 그대로 전체 폐기) |
| **운영 환경 Fail-Fast 검증** | `APP_ENV != "local"`일 때 기본 `JWT_SECRET_KEY`(또는 32바이트 미만 키) 사용, `ALLOW_DEV_LOGIN=true` 설정, 8자 미만의 `FAMILY_REGISTRATION_CODE`, 또는 HS256·HS384·HS512가 아닌 `JWT_ALGORITHM`(Phase 65) 설정 시 서버 기동을 즉시 차단 |
| **로그아웃 소유권 검증 및 세션 정리** | 백엔드 `POST /auth/logout`은 요청자의 `user_id`와 일치하는 Refresh Token만 폐기. Android 앱은 로그아웃 시 ① 서버 `/auth/logout` 호출 → ② `TokenStorage.clear()` → ③ 로컬 Room DB(`items`, `storage_locations`) 전체 삭제 → ④ `ExpiryCheckWorker.cancel()`을 일괄 수행하여 계정 전환 시 이전 데이터 잔류 및 알림 오발송을 방지. **Phase 75**: 로그아웃·세션 만료 때 마지막 유통기한 알림 날짜(`last_notified_date`)도 지워, 같은 기기에서 같은 날 다른 사용자가 로그인해도 그날 알림을 받음. 화면 상태(가구 목록·변경 이력·메뉴 추천·AI 사용량·초대 코드·기능 의견 목록 등)도 함께 비움. **Phase 77**: 토큰 갱신·로그인 저장·토큰 지우기는 `TokenRefresher` 한곳에서 같은 잠금과 세션 번호로 처리. 로그아웃(4초 제한)이 먼저 끝난 뒤 늦게 끝난 갱신은 새 토큰을 저장하지 않고(다음 실행 때 다시 로그인되지 않음) 새 리프레시 토큰을 서버에서 폐기만 시도. 액세스 토큰 만료로 로그아웃 요청이 갱신을 타면 요청 뒤 바뀐(갱신된) 리프레시 토큰으로 한 번 더 폐기 요청 |
| **세션 만료 정리 (Phase 53)** | Android `TokenAuthenticator`가 `/auth/refresh`에서 `401`/`403`을 받거나 새 토큰을 저장하지 못해 토큰을 지우면 `SessionEvents`로 알리고, `MainViewModel`이 로그아웃과 같은 정리(진행 중 동기화·AI 추천 폴링 취소 → 토큰·Room 삭제 → `ExpiryCheckWorker.cancel()` → 화면 상태 초기화)를 한 뒤 `로그인이 만료되었어요. 다시 로그인해 주세요.`를 안내하고 로그인 화면으로 돌아감. 일시적인 `5xx`·네트워크 오류에서는 토큰을 유지하고 정리하지 않음. **Phase 64**: ① 만료 신호는 사라지는 이벤트가 아니라 "처리하지 않은 만료" 상태(`SessionEvents.expiredPending`)로 남아, 화면이 구독하지 않는 동안 난 만료도 다음 구독 때(또는 다음 로그인 직전에) 한 번만 처리하며 처리 후 다시 울리지 않음. 로그인과 만료 정리는 같은 잠금으로 직렬화해 이전 만료가 새 세션을 지우지 않음 ② 직접 로그아웃과 달리 보내지 못한 장보기 체크(`pendingPurchased`)는 지우기 전에 사용자 id와 함께 기기 보관함(`PendingPurchaseVault`, SharedPreferences `pending_purchase_vault`)에 옮기고, 같은 사용자가 다시 로그인하면 되살려 보냄, 다른 사용자가 로그인하면 버림([장보기 명세 3.1](./04-shopping-list.md)). 사용자 id는 로그인·사용자 정보 조회 때 같은 보관함에 기록(만료 시점엔 토큰이 이미 지워져 있음) |
| **Android 저장소 및 백업 차단** | Android Keystore 기반 암호화 저장소에 보관하며, `allowBackup="false"` 또는 `data_extraction_rules.xml`을 통해 인증 토큰과 로컬 DB가 클라우드/ADB 백업으로 추출되지 않도록 차단. **Phase 89 키 저장소 일시 오류**: ① 액세스·리프레시 토큰은 키를 한 번 받아 함께 암호화(`TokenCipher.encryptAll`)하고, 실패하면 키를 지우지 않고 한 번 다시 시도하며, 키가 정말 깨졌을 때(`UnrecoverableKeyException`·`InvalidKeyException`(`KeyPermanentlyInvalidatedException` 포함))만 키를 새로 만들어 둘 다 새 키로 다시 저장(두 번째 토큰 암호화 중 키가 바뀌어 먼저 저장한 토큰을 못 읽는 일 방지) ② 복호화는 값·영구 무효(인증 태그 불일치·형식 오류·키 무효화)·일시 오류(`KeyStoreException`·`ProviderException` 등)로 나눠, 일시 오류는 짧게 두 번 더 시도(50·150ms). 그래도 실패하면 토큰 읽기는 "토큰 없음"이 아니라 `TokenUnavailableException`(요청은 연결 실패처럼 끝나고 세션을 지우지 않음)이고, 로그인 상태 화면 흐름은 마지막 값을 유지한 채 1·2·5초 간격으로 다시 읽음. 로그아웃은 리프레시 토큰을 못 읽어도 4초 제한 안에서 다시 읽어 서버 폐기를 보냄 ③ 복호화는 입출력 스레드에서 하고 같은 암호문은 메모리에 캐시(요청마다 붙이는 토큰도 캐시 사용, 로그아웃 때 비움) ④ 설정 파일(`auth_prefs`·알림·AI 엔진 선호)이 깨지면 빈 설정으로 바꿈(토큰 파일이면 로그아웃 상태) ⑤ `API_BASE_URL`을 해석하지 못해 API 호스트를 모르면 어떤 요청에도 토큰을 붙이지 않음 |

### 1.3 앱에서 비밀번호 바꾸기 (Phase 156)
- **서버 (`POST /api/v1/users/me/password`)**: 요청 `{"current_password", "new_password"}`. 새 비밀번호는 가입과 같은 규칙(8~128자 — 길이 위반 `422`, 공백만·NUL `400 INVALID_PASSWORD`, `server/src/admin.rs` `validate_new_password` 재사용)이고 지금 비밀번호와 같으면 `400 PASSWORD_UNCHANGED`입니다. 이 검사들은 시도 횟수를 세기 전에 거절합니다.
- **지금 비밀번호 확인과 잠금**: 로그인과 **같은 실패 횟수·잠금**(`failed_login_attempts`·`locked_until`, 함수 `count_password_attempt`)을 씁니다. 액세스 토큰을 가진 사람(예: 잠금 해제된 휴대폰을 잠깐 손에 넣은 사람)이 이 경로로 비밀번호를 무제한 추측하지 못하게 하려는 것입니다. 이 경로로 계정을 잠글 수 있는 정도는 아이디만 알아도 로그인 경로로 이미 가능하므로 새 위험이 아닙니다. IP 분당 제한(`/auth/*`와 같은 버킷)도 겁니다. 틀리면 `400 INVALID_CURRENT_PASSWORD`(401이면 앱이 토큰 만료로 보고 갱신·로그아웃을 타므로 400), 잠겨 있으면 `429 ACCOUNT_LOCKED`. 체험 로그인 계정(비밀번호 없음)은 `400 PASSWORD_NOT_SET`.
- **성공 처리**: 해시를 저장(확인한 해시와 같을 때만 — 그사이 다른 변경이 있었으면 덮어쓰지 않음)하고 실패 횟수·잠금을 지운 뒤, 그 사용자의 살아 있는 리프레시 토큰을 **모두** 폐기하고 이 기기용 새 토큰 쌍을 로그인과 같은 모양으로 돌려줍니다. 폐기 표시는 `replaced_by_id = -1`로, 다른 기기가 나중에 옛 토큰으로 갱신해도 탈취 의심 전체 폐기(방금 받은 새 토큰까지 사라짐) 없이 `401`만 받습니다. 다른 기기의 액세스 토큰은 만료(기본 30분)까지 남습니다. 응답에 토큰이 있어 `Idempotency-Key` 재생 대상에 넣지 않았습니다.
- **재시도·경합 (Phase 157)**: 응답이 사라져 같은 내용으로 다시 보내면 지금 비밀번호는 이미 바뀌어 틀립니다. 그래서 지금 비밀번호가 틀리면 같은 해시 차례 안에서 새 비밀번호와도 비교해, 같으면 이미 바뀐 것으로 보고 실패로 세지 않은 채(횟수·잠금 지움) 이 기기용 새 토큰 쌍만 돌려줍니다(다른 토큰은 첫 요청이 이미 폐기했고, 그 뒤 새 비밀번호로 로그인한 기기는 건드리지 않음). 시도 횟수는 두 비교가 모두 틀렸을 때만 세고, 잠긴 계정은 해시 확인 전에 바로 `429`. 확인한 사이 다른 요청이 먼저 바꿔 저장하지 못하면 `409 PASSWORD_CHANGE_CONFLICT`(앱 `잠시 뒤 다시 시도해 주세요`).
- **앱 (Android)**: 설정 `계정` 묶음의 `비밀번호 바꾸기` 바텀시트(Stitch `f9a85a9ffca4477893b1691893829d64`) — `지금 비밀번호`·`새 비밀번호`(도움말 `8자 이상`)·`새 비밀번호 한 번 더`, 각 칸 보기 아이콘, 자물쇠 아이콘과 `바꾸면 다른 기기에서는 다시 로그인해야 해요.`, `비밀번호 바꾸기`·`취소`. 보내기 전에 8~128자(코드 포인트)·공백만 아님·두 칸 같음·지금과 다름을 검사하고(`PasswordChangeRules`), 오프라인이면 보내지 않습니다. 성공하면 응답 토큰을 로그인과 같은 경로(`TokenRefresher.startSession` — 세션 번호를 올려 바꾸기 전에 시작한 갱신이 덮어쓰지 못함)로 저장하고 `비밀번호를 바꿨어요`. 틀린 지금 비밀번호는 `지금 비밀번호가 맞지 않아요`. 입력은 뷰모델 메모리에만 두어 회전에는 남고 프로세스가 끝나면 사라집니다(비밀번호를 저장 상태 `Bundle`에 넣지 않으려고 `rememberSaveable`을 쓰지 않음).

---

## 2. 가구(Household) 및 초대 코드 공유

### 2.1 가구 온보딩
- 로그인 직후 소속된 가구가 없는 사용자는 다음 두 가지 중 하나를 선택합니다:
  1. **새 우리집 만들기**: 가구 이름(예: "우리집") 입력 → 기본 보관 장소 템플릿(냉장고 > 냉장실/냉동실, 팬트리 등) 자동 생성 옵션 제공.
  2. **초대 코드로 참여하기**: 가족이 공유한 8자리 초대 코드 입력 → 즉시 가구 구성원(`MEMBER`)으로 합류.
- **중복 요청 방지 (Phase 72)**: `냉장고 공간 생성하기`·`참여하기` 요청이 끝날 때까지 두 버튼을 비활성화하고 생성 버튼에 진행 표시를 띄웁니다. 앱도 진행 중 요청을 다시 보내지 않아 느린 네트워크에서 두 번 눌러도 가구가 2개 생기지 않습니다.
- **초대 코드 입력·붙여넣기 (Phase 93, Android)**: `붙여넣기`는 클립보드 글에서 서버 글자(`23456789ABCDEFGHJKMNPQRSTUVWXYZ`, 앞뒤가 영문·숫자가 아닌 8자)로 된 코드를 찾아 넣습니다(여러 개면 마지막). 공유 문장 "우리집 냉장고 초대 코드: XXXXXXXX"를 통째로 붙여넣어도 코드만 들어가며, 못 찾으면 영문·숫자만 남겨 앞 8자를 넣습니다. 직접 입력은 영문·숫자만 남겨 대문자 8자로 정리하고(띄어쓰기·`-`·한글은 버림, 키보드 붙여넣기로 8자를 넘는 글이 들어오면 붙여넣기와 같이 코드를 찾음), 안내 예시는 띄어 쓰지 않은 `A7K9M2PQ`입니다. 입력칸은 영문 키보드(`KeyboardType.Ascii`)·대문자·자동 수정 끔·`이동(Go)` 키로 참여하며, 8자를 채웠을 때만 참여할 수 있고 서버 코드에 없는 글자(0·1·I·L·O)가 있으면 안내합니다(`InviteCodeInput`).
- **진행 표시 (Phase 93, Android)**: 진행 표시는 마지막으로 누른 버튼(`냉장고 공간 생성하기` 또는 `가족 공간 참여하기`)에만 띄웁니다(두 버튼 비활성은 Phase 72와 같음).
- **로그인·가입 화면 (Phase 93, Android)**: 탭·아이디·닉네임·등록코드·가구 별칭·기본 장소 선택·초대 코드 입력을 `rememberSaveable`로 보존해 회전·다크 모드 전환·채팅 앱 다녀오기에도 남습니다(비밀번호는 보존하지 않음). 로그인 비밀번호·가입 등록코드 칸의 완료 키로 제출하고, 입력칸에 화면 읽기용 이름(`contentDescription`), 표시·지우기 아이콘 버튼은 48dp 터치 영역·`비밀번호 표시` 같은 이름, `로그인`/`가족 등록` 세그먼트는 `Role.Tab`·선택 상태를 가집니다. 자동 완성 종류(`semantics { contentType }`)는 현재 쓰는 Compose UI 1.7.5에서 internal이라 보류합니다.
- **내보낸 구성원 재가입 차단 (Phase 81)**: 방장이 다른 구성원을 내보내면 그 가구의 초대 코드를 모두 지웁니다. 내보낸 사람이 아직 살아 있는 같은 코드로 바로 다시 들어오지 못하게 하기 위해서이며, 남은 가족을 부르려면 코드를 새로 발급합니다(본인이 나가는 경우는 마지막 구성원일 때만 지움). 가구 이름 변경도 다른 변경처럼 잠금 안에서 방장 권한을 다시 확인합니다.
- **로그인 반쯤 성공 (Phase 84)**: 로그인·가입·체험 로그인은 토큰을 저장한 뒤 `/users/me`로 가구를 확인합니다. 이 확인이 실패하면(연결 끊김·서버 오류) 예전에는 토큰만 남아 가구가 있는 사용자도 `우리집 만들기` 단계에 머물러 가구를 하나 더 만들 수 있었습니다. 이제 리프레시 토큰을 서버에서 폐기(최대 4초, 실패해도 무시)하고 기기 토큰을 지운 뒤 `로그인 후 우리집 정보를 확인하지 못했어요. 연결을 확인한 뒤 다시 로그인해 주세요.`를 안내합니다. 세션 만료로 보관한 장보기 체크(Phase 64)는 가구 확인이 끝난 뒤에 되살려, 세션을 지워도 사라지지 않습니다. 이전 버전에서 이미 토큰만 남은 경우(가구 ID 없음)는 앱이 서버에 연결될 때 가구 목록을 다시 확인하고, 확인하는 동안·실패하면 가구 만들기·참여 대신 진행 표시 또는 오류와 `다시 확인`·`로그아웃`을 보여 줍니다(로그아웃 때 보내지 못한 장보기 체크가 있으면 확인 대화상자). 가구 목록에 가구가 하나도 없으면 이전 가구 선택을 지웁니다.
- **가구에서 내보내짐 (Phase 84)**: 새로고침 때 받은 가구 목록에 현재 가구가 없거나, 품목·보관 장소 동기화가 `403`이면 가구 목록을 다시 받아 확인합니다. 현재 가구가 없으면 그 가구의 저장된 품목·보관 장소·장보기·카테고리를 기기에서 지우고, 다른 가구가 있으면 첫 가구로 바꾸며(`이전 우리집에 더 이상 참여하고 있지 않아 다른 우리집으로 바꿨어요.`), 없으면 가구 선택을 지워 가구 만들기·참여 단계로 보냅니다(`우리집에 더 이상 참여하고 있지 않아요. …`). 이전 가구의 동기화 오류 배너는 남기지 않습니다.
- **가구 전환 뒤 늦은 결과 (Phase 72)**: 가구를 바꾸면 새 가구 id를 먼저 저장한 뒤 화면 상태를 비웁니다. 이전 가구에서 시작한 소비·폐기·묶음 작업·초대 코드 발급·변경 이력·월별 통계·AI 메뉴 조회 결과는 반영 직전에 시작한 가구가 아직 현재 가구인지 확인하고, 아니면 화면에 반영하지 않습니다(이전 가구의 `다시 담기` 안내나 초대 코드가 새 가구 화면에 뜨지 않음). 품목 등록 중 전환하면 새 가구의 등록 입력을 지우지 않고 `이전 우리집에 등록했어요` 안내만 띄웁니다. **Phase 84**: 새로고침 2단계(구성원 수·변경 이력·월별 통계·AI 메뉴 추천·상태·사용량)도 반영 직전에 같은 확인을 하고, 가구를 바꾸면 진행 중인 핵심 새로고침도 바로 취소합니다.

### 2.2 역할 및 권한 매트릭스
| 기능 | OWNER (방장) | MEMBER (구성원) |
|---|:---:|:---:|
| 보관 장소 / 품목 조회·등록·수정·소비·폐기 | O | O |
| 변경 이력 조회 | O | O |
| 초대 코드 발급 및 관리 | O | X |
| 가구 이름 변경 / 구성원 추방 | O | X |
| 방장 넘기기 (Phase 59) | O | X |
| 가구 탈퇴 | (다른 구성원이 있으면 방장을 넘긴 뒤 가능) | O |

- **앱의 방장 전용 동작 (Phase 93, Android)**: 서버가 방장에게만 허용(`403`)하는 동작은 화면에서도 구성원에게 막습니다(`HouseholdRolePolicy`, 역할을 모르면 구성원으로 봄). `전체` 탭 초대 코드 시트는 구성원에게 발급 버튼 대신 `초대 코드는 방장만 발급할 수 있어요`를 보여 주고 메뉴 행에는 `방장만 발급`을 표시합니다. `내 정보 · 냉장고 이름` 시트의 냉장고 이름은 구성원에게 읽기 전용(비활성)이며 `방장만 변경할 수 있어요` 안내를 붙이고, 저장할 때 냉장고 이름은 보내지 않습니다. **Phase 101**: `냉장고` 탭 상단 가구 메뉴의 `냉장고 이름 수정`도 같은 규칙으로 구성원에게 비활성·`방장만 변경할 수 있어요` 안내를 붙이고 이름 변경 창을 열지 않습니다(창이 열린 채 방장 위임·가구 전환으로 역할이 바뀌면 닫음, `InventoryHouseholdRename`).
- **프로필 시트 저장 결과 (Phase 93, Android)**: `내 정보 · 냉장고 이름` 시트는 바뀐 값만(`ProfileSaveRequest`) 한 번의 `MainViewModel.updateProfile`로 닉네임 → 냉장고 이름 순서로 보내고, 결과를 한 안내로 합칩니다(`닉네임과 냉장고 이름을 변경했습니다.`, 한쪽 실패면 `닉네임을 변경했습니다.` + `냉장고 이름: …`, `ProfileSaveOutcome`). 저장 중에는 `저장하는 중...`·버튼 비활성, 모두 성공했을 때만 시트를 닫고, 실패하면 입력을 둔 채 시트 안에 이유를 보여 줍니다(성공한 쪽은 다시 보내지 않음). 이 시트와 다른 설정 시트의 열림 상태·입력은 `rememberSaveable`로 보존합니다. (같은 방식이던 `동네 · 단골 마트` 시트는 Phase 261에서 제거했습니다.)
- **동네·단골 마트 (Phase 261–264에서 제거)**: 앱에는 `동네 · 단골 마트` 설정이 없고 위치 설정 API를 부르지 않습니다. `PATCH /households/{id}/location-settings`는 구버전 앱을 위해 남아 있어 요청 형식만 검사하고(`region_name` 100자·`preferred_marts` 255자·한 줄, 구성원이 아니면 `403`·`404`, `partial` 값은 쓰지 않음) **아무것도 저장하지 않으며** 가구 응답을 `200`으로 돌려줍니다. 가구 응답의 `region_name`·`preferred_marts`는 언제나 `null`이고, 저장돼 있던 값은 배포 때 정리 명령(`scrub-location-data`)이 지웁니다. AI 메뉴 추천은 지역·마트 정보를 쓰지 않습니다.

### 2.2.1 방장 넘기기와 소유자 없는 가구 방지 (Phase 59)
- **방장은 한 명**: 가구를 만든 사람이 `OWNER`이고 나머지는 `MEMBER`입니다. 방장 넘기기(`PATCH /households/{id}/members/{user_id}`, 본문 `{"role": "OWNER"}`)는 대상 구성원을 `OWNER`로, 요청한 방장을 `MEMBER`로 한 번에 바꿔 방장이 늘 한 명이 되게 합니다. 방장만 호출할 수 있고(`403`), 대상은 같은 가구 구성원이어야 하며(`404 MEMBER_NOT_FOUND`), 자기 자신에게는 넘길 수 없습니다(`400 CANNOT_TRANSFER_TO_SELF`). 변경 이력에 `MEMBER`/`OWNER_TRANSFERRED`로 남깁니다.
- **방장의 탈퇴**: 다른 구성원이 있으면 유일한 방장은 나갈 수 없고(`400 LAST_OWNER_CANNOT_LEAVE`), 먼저 방장을 넘긴 뒤 `MEMBER`로서 나갑니다. 혼자 남은 방장은 바로 나갈 수 있습니다.
- **마지막 구성원이 나갈 때**: 그 가구의 남은 초대 코드를 같은 트랜잭션에서 지웁니다. 예전에는 코드가 남아 그 코드로 들어온 사람이 방장 없는 가구(이름 변경·초대 불가)의 구성원이 됐습니다. 가구 데이터(보관 장소·품목·이력 등)는 지우지 않습니다.
- **참여 시 방장 확인**: 방장이 없는 가구에는 참여할 수 없습니다(`409 HOUSEHOLD_HAS_NO_OWNER`, 사용 횟수 미차감). Phase 59 이전에 생긴 방장 없는 가구를 막기 위한 확인입니다.
- **동시 요청**: 탈퇴·추방, 참여, 방장 넘기기, 초대 코드 발급은 PostgreSQL에서 가구 단위 advisory lock(`Members` 범위)을 잡은 뒤(SQLite는 `BEGIN IMMEDIATE`) 요청자 역할을 다시 확인합니다. 마지막 방장의 탈퇴와 참여가 동시에 와도 둘 중 하나만 성공하고, 두 방장 넘기기가 동시에 와도 하나만 성공합니다.
- **앱 화면**: Phase 156 `가족 구성원` 화면에서 방장 넘기기·내보내기·나가기를 합니다(아래 2.2.2절).

### 2.2.2 가족 구성원 화면 (Phase 156, Android)
- **열기**: 설정 `가족 및 알림` 묶음의 `가족 구성원`(구성원 수 표시) → 탭 화면 위에 덮어 여는 하위 화면(Stitch `da2142f6fdce4a9c92881d603091548e`, Phase 149 `못 먹는 재료`와 같은 방식). 연 가구 id를 기억해 가구가 바뀌면(나가기·전환) 닫힙니다.
- **내용**: 카드 `<가구 이름> · 구성원 N명`, 구성원 줄(64dp 이상) 이니셜 원·별명(내 줄은 ` (나)`)·`방장`/`구성원` 배지. 방장 판단은 서버 구성원 목록의 내 줄 역할(`GET /users/me`의 id와 `GET .../members`)로 합니다. 방장에게만 다른 구성원 줄에 `⋮` 메뉴(`방장 넘기기`, 빨간 `내보내기`), 방장에게만 `초대 코드 만들기`(기존 초대 시트를 엶). 아래 빨간 테두리 `이 가구에서 나가기`와 안내 `방장은 다른 구성원에게 방장을 넘긴 뒤 나갈 수 있어요.`.
- **확인 창**: `엄마님에게 방장을 넘길까요? 나는 구성원이 돼요.`(`PATCH .../members/{id}` `{"role":"OWNER"}` — 서버가 대상 `OWNER`·나 `MEMBER`로 함께 바꿈), `엄마님을 이 가구에서 내보낼까요?`(`DELETE .../members/{id}`), `이 가구에서 나갈까요? 냉장고 목록을 더 볼 수 없어요.`(`DELETE .../members/{내 id}`). 다른 구성원이 있는 유일한 방장이 나가려 하면 보내지 않고 `방장을 먼저 다른 구성원에게 넘겨 주세요.`(서버 `LAST_OWNER_CANNOT_LEAVE`도 같은 문구).
- **진행·오류**: 오프라인이면 보내지 않고, 한 번에 하나의 동작만(진행 중 버튼 비활성·진행 표시). 실패 문구는 화면 안에 보이고, `403`(이미 방장이 아님)·`404`(이미 나간 구성원)면 목록과 가구 역할을 다시 받습니다. **Phase 157**: 나가기(나 자신)에서는 `404`·`403`을 앞선 나가기 응답이 사라진 것(서버는 이미 내보냄)으로 보고 아래 `나간 뒤` 처리를 그대로 합니다.
- **나간 뒤**: Phase 84 내보내짐 처리와 같이 그 가구의 기기 목록(품목·장소·장보기·카테고리)을 지우고, 남은 가구가 있으면 첫 가구로 바꾸고(`이 가구에서 나갔어요. 다른 가구로 바꿨어요.`), 없으면 가구 선택(만들기·참여) 단계로 갑니다(`이 가구에서 나갔어요.`, 요약 알림 지움).

### 2.3 초대 코드 및 남용 방지 정책
- 혼동되기 쉬운 문자(`0`, `O`, `1`, `I`, `L`)를 제외한 영문 대문자+숫자 8자리 생성.
- 기본 만료 시간 24시간, 기본 최대 사용 횟수 5회 (생성 시 변경 가능).
- **활성 초대 코드 수 상한 (Phase 128)**: 가구당 활성 코드(만료 전이고 사용 횟수가 남은 코드)는 최대 10개입니다. 11번째를 만들면 오류로 막지 않고 가장 오래된 활성 코드를 폐기(삭제)한 뒤 새 코드를 만듭니다 — 방장이 초대를 못 하게 되는 일이 없고, 오래 묵은 코드가 쌓이지 않습니다. 폐기된 코드로 참여하면 `404 INVALID_INVITE_CODE`입니다. 만료·다 쓴 코드는 세지 않습니다(만료 코드는 기존 정리 작업이 지움). 개수 확인과 폐기는 구성원 잠금(`Members`) 안에서 합니다.
- **앱의 초대 코드 표시 (Phase 93, Android)**: 발급 응답의 `expires_at`·`max_uses`·`used_count`를 함께 보관하고 코드 아래에 `12/16 14:30까지 · 5회 사용 가능`(KST)을 보여 줍니다. 화면은 30초마다 현재 시각과 비교해 만료된 코드를 지우고(메뉴 행·시트 모두 `발급된 코드 없음`으로), 발급 요청 중에는 버튼을 비활성화하고 `발급하는 중...`을 보여 줘 연타로 코드가 여러 개 생기지 않게 합니다(`InviteCodeDisplay`, `MainViewModel.generateInviteCode`의 진행 중 확인). 남은 횟수는 발급 시점 값이라 다른 사람이 참여해도 바로 줄지 않습니다.
- 이미 해당 가구에 소속된 사용자가 코드를 입력하면 중복 가입 없이 안내 메시지 반환.
- **동시 참여 경합(Race Condition) 방지**: `/households/join` 처리 시 `used_count < max_uses` 조건을 포함한 원자적 업데이트(또는 행 잠금)로 동시 요청 시 최대 사용 횟수 초과 가입을 방지합니다.
- **잠금 뒤 초대 재확인 (Phase 91)**: 참여는 가구 잠금(`Members`)을 잡은 뒤 초대 코드를 다시 읽습니다. 잠금을 기다리는 사이 탈퇴·내보내기로 초대가 지워졌으면 `404 INVALID_INVITE_CODE`(예전에는 `400 INVITE_CODE_EXHAUSTED`), 그사이 만료됐으면 `400 INVITE_CODE_EXPIRED`입니다.
- **사용자당 가구 수 상한 (Phase 91)**: 한 사람이 만들거나 참여한 가구(소속)는 최대 20개입니다. 넘으면 가구 생성·초대 참여 모두 `409 HOUSEHOLD_LIMIT_REACHED`(`가구는 한 사람당 최대 20개까지 만들거나 참여할 수 있습니다. …`)이고 초대 사용 횟수는 차감하지 않습니다. 같은 사용자의 동시 생성·참여는 사용자 단위 잠금(PostgreSQL advisory lock, 가구 잠금보다 먼저)으로 직렬화해 상한을 넘지 않습니다.
- **문자열 NUL 문자 (Phase 91)**: 가구 이름·닉네임·초대 코드 등 모든 요청 문자열에 NUL 문자(`\u0000`)가 있으면 `422`(`string_pattern_mismatch`)로 거절합니다. 예전에는 PostgreSQL이 저장을 거부해 `500`이 났습니다.
- **Rate Limiting (무차별 대입 방어)**: 8자리 초대 코드 무차별 대입 및 인증 남용을 막기 위해 `/households/join` 및 `/auth/*` 엔드포인트에 IP/사용자 기준 요청 횟수 제한(`429 TOO_MANY_REQUESTS`)을 적용합니다.

---

## 3. 가족 변경 이력 (Activity Log)

가족 구성원 간 "누가 마지막 우유를 마셨는지", "새로 사 온 식재료를 어디에 넣었는지" 쉽게 파악할 수 있도록 모든 주요 변경 사항을 기록합니다.

### 기록 대상 이벤트
- **품목**: 등록(`CREATED`), 수량/정보 수정(`UPDATED`), 보관 장소 이동(`MOVED`), 소비 완료(`CONSUMED`), 폐기(`DISCARDED`), 삭제(`DELETED`)
- **보관 장소**: 생성(`CREATED`), 이름/위치 변경(`UPDATED`), 삭제(`DELETED`)
- **구성원**: 초대 코드로 합류(`JOINED`), 탈퇴(`LEFT`), 방장 넘기기(`OWNER_TRANSFERRED`, Phase 59)

### UI 표시 예시
- *"민수님이 `주방 냉장고 > 냉장실`에 **서울우유 1L (2팩)**을 등록했습니다. · 10분 전"*
- *"지영님이 **계란 30구** 수량을 `12개 → 8개`로 소비했습니다. · 1시간 전"*
- **날짜는 KST (Phase 104)**: 서버는 `created_at`을 UTC(`...Z`)로 보내므로 앱 설정 화면의 변경 이력 줄은 KST 날짜(`yyyy-MM-dd`)로 바꿔 보여 줍니다(00:00~08:59 KST 기록이 전날로 보이지 않음). 시각을 해석하지 못하면 문자열 앞 10자리를 그대로 씁니다.
- **배지 이름·되돌리기 (Phase 158)**: 배지는 한국어로만 보입니다 — `RESTORED` `되돌림`, `DISCARDED` `폐기`(`DELETED`는 `삭제`), 모르는 종류는 `변경`, 이름 없는 기록은 `품목`·`보관 장소` 같은 대상 이름. 큰 글씨(1.3배~)에서는 날짜를 다음 줄로 내려 품목 이름 자리를 남깁니다. 품목의 `CONSUMED`·`DISCARDED`·품목까지 버린 `LOT_DISCARDED`(`item_discarded: true`) 기록이 24시간 안이고 지금 가구의 기록이며 기기 목록에서 품목이 보관 중이 아니면(같은 품목은 가장 최근 끝냄 기록만) 줄에 `되돌리기`가 보이고, 기록의 가구로 `POST .../items/{item_id}/restore`를 보냅니다. `409`면 `되돌릴 수 없어요`를 알리고 그 줄 버튼을 숨깁니다. 기록 목록은 시트 하나의 세로 스크롤에 그대로 놓습니다(안쪽 높이 제한 스크롤 없음).

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2027-01-01 | Phase 269: 전체 탭 설정에 `AI 추천 방식`(AI 엔진 선택) 추가 | `FamilyAndSettingsScreen.kt` |
| 2027-01-01 | 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침 | (문서) |
| 2027-01-01 | Phase 264: 가구의 동네·단골 마트 값은 저장하지 않고 응답에 `null`, 저장돼 있던 값은 배포 때 정리 | `server/src/routes/households.rs`, `server/src/admin_scrub.rs` |
| 2027-01-01 | Phase 261: 앱에서 `동네 · 단골 마트` 설정 제거(사용자 요청). 앱은 `location-settings` API 를 부르지 않음 | `FamilyAndSettingsScreen.kt`, `MainViewModel.kt` |
| 2027-01-01 | Phase 260: 구성원 목록 응답에서 `email` 제거. 빈 가구 정리·계정 삭제는 설계만 정리(로드맵 Phase 260) | `server/src/routes/households.rs` |
| 2026-12-25 | Phase 243: 가입 시 비밀번호 해시를 가입 잠금 밖에서 계산(먼저 확인 → 해시 → 잠금 안에서 다시 확인). 오류 순서는 그대로 | `server/src/routes/auth.rs` |
| 2026-12-25 | Phase 235: 가입 화면 문구(인원 숫자 제거, 등록코드·초대 코드가 다른 코드라는 안내, 닉네임 예시) | `AuthOnboardingScreen.kt`, `Phase235Policies.kt` |
| 2026-12-25 | Phase 209: 설정 탭 `최근 활동 이력` 창의 `더 보기`(이전 기록을 30건씩 이어 보기, 서버의 기존 `cursor` 사용). Stitch 화면 `4bf04cedba8d4549b4079d1163388bac` | `FamilyAndSettingsScreen.kt`, `MainViewModel.kt`, `FridgeRepository.kt` |
| 2026-12-24 | Phase 204: 초대 코드 참여 창에 헷갈리는 글자 안내, 실패 문구를 화면 아래 안내로도 표시. 강제 업데이트 창이 떠 있는 동안 앱으로 돌아올 때마다 다시 확인 | `HouseholdMembersScreen.kt`, `MainViewModel.kt`, `Phase184Policies.kt` |
| 2026-12-24 | Phase 201: 가족 구성원 화면 `초대 코드로 다른 가구 참여`(코드 입력 창, 성공하면 그 가구로 전환, 이전 가구는 유지). Stitch 화면 `f9fc35a94d4f4702bdeaa5a3cc112cba` | `HouseholdMembersScreen.kt`, `MainViewModel.kt` |
| 2026-12-24 | Phase 183: 쓰던 주소 전체의 시도를 계정 단위로도 셈(계정 상한의 3배), 로그인 때 같은 사용자가 아니면 기기 캐시 비움 | `server/src/routes/auth.rs`, `FridgeRepository.kt` |
| 2026-12-22 | Phase 181: 쓰던 주소의 기억·잠금을 비밀번호에 묶음(재설정·변경하면 초기화), 비밀번호 변경도 쓰던 주소에서는 주소 횟수 사용 | `server/src/login_guard.rs`, `server/src/routes/auth.rs` |
| 2026-12-22 | Phase 177: 최근 그 계정으로 로그인·갱신한 주소의 로그인 실패는 계정 잠금과 따로 셈 | `server/src/login_guard.rs` |
| 2026-12-22 | Phase 173·174: 계정 목록·삭제 명령, 가입 마감 안내 문구, 없는 아이디도 같은 로그인 실패·잠금 응답 | `server/src/admin_users.rs`, `server/src/login_guard.rs` |
| 2026-12-22 | Phase 166·168: 운영에서 공개된 예시 가입 코드는 가입 비활성, 로그인 전 인증 경로 전용 동시 처리 자리 16개·본문 16KB | `server/src/config.rs`, `server/src/routes/auth.rs` |
| 2026-12-18 | Phase 158: 3절 활동 기록 배지 한국어(`되돌림`·`폐기`·모르는 종류 `변경`, 대상 이름), 큰 글씨 날짜 다음 줄, 24시간 안 소비·폐기 기록 `되돌리기`(지금 가구·보관 중 아님·`409` 뒤 숨김), 겹친 스크롤 없앰 | `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase158Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/domain/model/DomainModels.kt` |
| 2026-12-18 | Phase 157: 재설정 명령 토큰 폐기 표시(-1), 유예 밖 재사용에서 후속 토큰이 상한·비밀번호 변경으로 폐기됐으면 401만, 비밀번호 바꾸기 재시도(새 비밀번호 일치 → 200·실패로 안 셈)·`409 PASSWORD_CHANGE_CONFLICT`, 가구 나가기 `404`·`403`은 이미 나간 것으로 | `server/src/admin.rs`, `server/src/routes/auth.rs`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase157Policies.kt` |
| 2026-12-18 | Phase 156: 1.3절 앱에서 비밀번호 바꾸기(`POST /users/me/password`, 로그인과 같은 잠금, 모든 리프레시 토큰 폐기·이 기기 새 토큰, 바텀시트), 2.2.2절 가족 구성원 화면(방장 넘기기·내보내기·나가기, 확인 창, 나간 뒤 가구 전환·가구 없음) | `server/src/routes/auth.rs`, `android/app/src/main/java/com/fridge/manager/ui/screens/HouseholdMembersScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/PasswordChangeSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase156Policies.kt` |
| 2026-12-18 | Phase 154: 서버 `reset-password <아이디>` 명령(표준 입력, 가입 규칙·해시, 잠금 해제, 리프레시 토큰 폐기), Android 토큰 갱신 네트워크 오류 때 같은 토큰으로 최대 2번 바로 다시 시도(0.3초·1초, 4xx 없음) | `server/src/admin.rs`, `server/src/main.rs`, `android/app/src/main/java/com/fridge/manager/core/network/TokenRefresher.kt` |
| 2026-12-15 | Phase 136: 위치 설정 `partial: true` 부분 수정(보낸 칸만, `null` 그대로·`""` 지움, `partial` 없으면 이전 동작), 앱 동네·단골 마트 시트는 바뀐 칸만 전송 | `server/src/routes/households.rs`, `server/tests/phase136_concurrency.rs`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase136Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt` |
| 2026-12-15 | Phase 128: 가구당 활성 초대 코드 10개 — 넘으면 가장 오래된 활성 코드를 폐기하고 새로 만듦(2.3) | `server/src/routes/households.rs`, `server/tests/phase128_limits.rs` |
| 2026-12-15 | Phase 122: 계정 잠금 항목(1.1)에 Phase 111 서버 남은 잠금 시간(문구의 분 — 올림·최소 1, `details.retry_after_seconds` 남은 초) 반영(문서만) | `server/src/routes/auth.rs` |
| 2026-12-15 | Phase 114(Android): 가족·설정 화면 — 구성원 수를 모르면 활동 작성자 수로 짐작하지 않고 `가족 –명`, 최근 활동 메뉴 `최근 N건`, 진단 기록 `비우기`·의견 메모 삭제 확인 창·메모 삭제 진행 중 막기, 의견 초안 회전 유지, 알림 스위치 행 토글 역할 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase114Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/FeatureRequestSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/DiagnosticLogSheet.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt` |
| 2026-12-15 | Phase 111(Android): 가구 설정 단계에서 로그아웃(또는 로그인 성공)하면 비밀번호·가족 등록코드·보기 상태 비움, 서버 `422`(`detail[0]`)를 필드별 한국어 문구로(가입 검증 오류에 `인증에 실패했습니다` 안 보임), 가입 입력 규칙을 서버와 같게(아이디 `^[A-Za-z0-9_-]{3,32}$`·비밀번호 8~128 코드 포인트·닉네임 1~100자·제어 문자 없음) 입력칸 아래 안내, 우리집 별칭·닉네임·냉장고 이름 100자 제한·제어 문자 거절, 가구 만들기·참여 성공 뒤 사용자 정보 조회만 실패하면 실패 문구 대신 안내·가구 선택 유지 | `android/app/src/main/java/com/fridge/manager/ui/main/Phase111Policies.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ValidationErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt` |
| 2026-12-15 | Phase 104: 변경 이력 날짜를 UTC 문자열 앞 10자리 대신 KST 날짜로 표시(해석 실패 시 앞 10자리)(3) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase104Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt` |
| 2026-12-15 | Phase 101: `냉장고` 탭 가구 메뉴의 `냉장고 이름 수정`도 방장만(구성원·역할 모름은 비활성·`방장만 변경할 수 있어요`, 역할이 바뀌면 열린 창 닫음)(2.2) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase101Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt` |
| 2026-12-15 | Phase 93: 초대 코드 붙여넣기는 공유 문장에서 서버 글자 8자리 코드를 찾아 넣고(없으면 영문·숫자 앞 8자), 직접 입력은 영문·숫자만 대문자 8자·영문 키보드·자동 수정 끔·`이동` 키로 참여, 구성원에게 초대 코드 발급 숨김·냉장고 이름 읽기 전용(`방장만 변경할 수 있어요`), 프로필 시트는 한 번의 요청으로 저장하고 안내를 합쳐 성공했을 때만 닫음(지역 시트도), 로그인·가구 설정 입력과 설정 시트 `rememberSaveable`, 초대 코드 만료 시각·남은 횟수 표시·만료 시 지우기·발급 중 막기, 만들기/참여 진행 표시 분리, 완료 키로 제출·입력칸 이름·48dp·`Role.Tab`(2.1, 2.2, 2.3) | `android/app/src/main/java/com/fridge/manager/ui/main/Phase93Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt` |
| 2026-12-15 | Phase 91: 초대 참여는 가구 잠금 뒤 초대를 다시 읽어 지워졌으면 `404 INVALID_INVITE_CODE`·만료 재확인, 사용자당 가구(소속) 20개 상한 `409 HOUSEHOLD_LIMIT_REACHED`(생성·참여, 사용자 단위 잠금), 요청 문자열 NUL 문자 `422` | `server/src/routes/households.rs`, `server/src/services/household_lock.rs`, `server/src/extract.rs`, `server/src/routes/auth/fields.rs`, `server/tests/phase91_hardening.rs` |
| 2026-12-15 | Phase 90: 로그인 시도를 비밀번호 검사 전에 먼저 세어 동시 시도도 잠금 상한까지만 검사, 해시·검증 동시 실행 상한(`AUTH_HASH_MAX_CONCURRENCY`, 초과 대기 시 `503 AUTH_BUSY`), 가입 마감 여부를 등록코드보다 먼저 확인 | `server/src/routes/auth.rs`, `server/src/state.rs`, `server/src/config.rs` |
| 2026-12-15 | Phase 89: 토큰 함께 암호화·일시 오류에 키 지우지 않음(키가 깨졌을 때만 새 키로 둘 다 다시 저장), 복호화 일시 오류와 영구 오류 구분(일시 오류는 다시 시도·로그인 상태 유지·로그아웃 서버 폐기 유지), 입출력 스레드 복호화·암호문 캐시, 설정 파일 손상 시 빈 설정, 기본 주소 해석 실패면 토큰 미첨부(1.2) | `android/app/src/main/java/com/fridge/manager/core/datastore/TokenCipher.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenStorage.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenReadPolicy.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/DataStoreCorruption.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt` |
| 2026-12-15 | Phase 84: 연결 화면 `저장된 목록 보기`(오프라인·점검 중 진입, 강제 업데이트는 계속 막음)·연결 상태 배너, 연결 화면 실패 상태도 네트워크 복구 때 자동 재확인, 로그인 직후 가구 확인 실패면 세션 삭제·안내, 토큰만 있고 가구 ID가 없으면 가구 다시 확인·`다시 확인`·`로그아웃`, 내보내진 가구 감지(목록에 없음·동기화 `403`) 시 저장 데이터 삭제 후 다른 가구 또는 가구 선택 단계, 늦은 보조 새로고침 반영 안 함 | `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/LaunchConnectionGateScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase84Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt` |
| 2026-12-15 | Phase 81: 구성원 내보내면 초대 코드 삭제, 점검 모드 서버 `503 MAINTENANCE`, `/health` 최신 버전을 `/releases`와 같은 검사로, 이름 변경 잠금 안 권한 재확인 | `server/src/routes/households.rs`, `server/src/lib.rs`, `server/src/routes/health.rs`, `server/src/routes/releases.rs` |
| 2026-12-15 | Phase 77: 로그아웃 뒤 늦게 끝난 토큰 갱신이 토큰을 저장하지 않음(세션 번호), 로그아웃 중 갱신되면 새 리프레시 토큰도 폐기 요청 | `android/app/src/main/java/com/fridge/manager/core/network/TokenRefresher.kt`, `android/app/src/main/java/com/fridge/manager/core/network/AuthNetwork.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt` |
| 2026-12-15 | Phase 75: 로그아웃·세션 만료 시 마지막 유통기한 알림 날짜(`last_notified_date`) 삭제 | `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt` |
| 2026-12-15 | Phase 72: 우리집 만들기·참여 진행 중 버튼 비활성·중복 요청 방지, 가구 전환 뒤 이전 가구 결과 반영 안 함(2.1) | `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/ActionGuards.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt` |
| 2026-12-14 | Phase 63: 로그인 실패 카운터의 잠금 만료 판단·증가를 한 문장으로 처리(동시 실패 누락 방지). | `server/src/routes/auth.rs` |
| 2026-12-14 | Phase 59 잠금 방식을 가구 단위 advisory lock(`Members` 범위)으로 변경(`households` 행 `FOR UPDATE`는 가구를 참조하는 다른 쓰기까지 막음). | `server/src/routes/households.rs` |
| 2026-11-21 | 운영 로그인 제공자를 Kakao 단일로 변경하고 카카오톡 로그인 구현 체크리스트(Kakao Developers·Android·FastAPI) 추가 | `docs/03-features/01-auth-and-household.md` |
| 2026-11-21 | `/health` 점검 모드·최소 앱 버전 필드 추가, 4초 짧은 헬스체크 타임아웃 및 재방문 사용자 오프라인 우선 진입 구현 | `docs/03-features/01-auth-and-household.md`, `server/app/core/config.py`, `server/app/main.py`, `android/...` |
| 2026-11-21 | Google 로그인 버튼 제거, `카카오로 시작하기` 버튼 임시 무반응 처리, `/auth/dev-login` 404 해소를 위해 `ALLOW_DEV_LOGIN` 설정 도입 (`true` 기본값) | `docs/03-features/01-auth-and-household.md`, `server/app/core/config.py`, `server/app/api/routers/auth.py`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt` |
| 2026-11-21 | 보안 하드닝 명세 추가 — 운영 환경 Fail-Fast 검증, Refresh Token 재사용 탈취 감지(Reuse Detection), 로그아웃 소유권 검증 및 로컬 Room 캐시/워커 일괄 정리, 초대 코드 원자적 차감 및 Rate Limiting 정책 반영 | `docs/03-features/01-auth-and-household.md` |
| 2026-11-22 | 백엔드 보안 하드닝 구현 완료 (Fail-Fast, Reuse Detection, 로그아웃 소유권 403, 초대 코드 원자적 차감, Rate Limiting 429) | server/app/core/config.py, server/app/core/rate_limit.py, server/app/main.py, server/app/api/routers/auth.py, server/app/api/routers/households.py, server/Caddyfile, server/entrypoint.sh, server/tests/test_security_hardening.py |
| 2026-11-22 | Android 로그아웃 일괄 정리(/auth/logout 호출 + TokenStorage.clear() + Room clearAllTables() + ExpiryCheckWorker.cancel()) 구현 | android/.../FridgeRepository.kt, MainViewModel.kt |
| 2026-11-25 | Kakao/Google 소셜 로그인 제거 및 부부 2인 전용 백엔드 자체 인증(아이디·비밀번호 + `FAMILY_REGISTRATION_CODE`, 최대 2명 제한, scrypt 해싱, 5회 실패 시 15분 잠금) 명세로 개편 | `docs/03-features/01-auth-and-household.md` |
| 2026-12-14 | Phase 59: 방장 넘기기 API(2.2.1절), 마지막 구성원 탈퇴 시 초대 코드 삭제, 방장 없는 가구 참여 거부(`409 HOUSEHOLD_HAS_NO_OWNER`), 가구 행 잠금으로 탈퇴·참여·넘기기 경합 차단. 앱 화면은 별도 Phase(시안 필요) | `server/src/routes/households.rs`, `server/tests/household_ownership.rs` |
| 2026-12-14 | Phase 64: 세션 만료 신호를 상태로 바꿔 구독 전 만료도 처리, 만료 시 보내지 못한 장보기 체크를 사용자와 함께 보관·같은 사용자 재로그인 때 전송 | `android/.../core/datastore/SessionEvents.kt`, `android/.../core/datastore/PendingPurchaseVault.kt`, `android/.../data/repository/FridgeRepository.kt`, `android/.../ui/main/MainViewModel.kt` |
| 2026-12-14 | Phase 53: 토큰 갱신 거절(세션 만료) 시 로그아웃과 같은 정리 + 안내 문구, 로그아웃 시 기능 의견 목록도 비움 | `android/.../core/network/AuthNetwork.kt`, `android/.../core/datastore/SessionEvents.kt`, `android/.../ui/main/MainViewModel.kt` |
| 2026-12-14 | Phase 65: 리프레시 토큰 회전·재사용 처리 사용자 단위 직렬화(PostgreSQL), 지원하지 않는 `JWT_ALGORITHM` 운영 기동 차단, 알고리즘 표기 수정(1.2절) | `server/src/routes/auth.rs`, `server/src/services/household_lock.rs`, `server/src/config.rs` |
| 2026-12-15 | Phase 76: 리프레시 회전 응답 유실 후 재시도(유예 120초 안·후속 토큰 살아 있음)는 새 토큰 재발급, 기본 유예 0초 → 120초 | `server/src/routes/auth.rs`, `server/src/config.rs`, `server/migrations/{postgres,sqlite}/0016_add_refresh_replaced_by.sql` |
