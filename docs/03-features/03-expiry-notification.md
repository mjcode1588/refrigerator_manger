# 03. 유통기한·소비기한 정책 및 로컬 알림 명세

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-18  
> **관련 문서**: [전체 시스템 아키텍처](../02-architecture/01-system-architecture.md), [Android 개발 가이드](../04-guides/02-android-setup.md)

---

## 1. D-Day 계산 및 상태 분류 정책

모든 D-Day 계산은 **사용자 기기의 로컬 날짜(KST 기준 `Asia/Seoul`)**를 기준으로 `expiry_date - today` 일수 차이로 산출합니다.

| 상태 | 조건 | 배지 표기 예시 | 색상 가이드 |
|---|---|---|---|
| **만료 (EXPIRED)** | `d_day < 0` | `D+2 (만료)` | Red |
| **당일 만료 (TODAY)** | `d_day == 0` | `D-Day` | Deep Orange / Red |
| **임박 (EXPIRING_SOON)** | `1 <= d_day <= alert_days` (기본 3일) | `D-1`, `D-3` | Amber / Orange |
| **여유 (SAFE)** | `d_day > alert_days` | `D-14` | Green / Neutral |
| **기한 없음 (NONE)** | `expiry_date == null` | `기한 없음` | Gray |

- `status != ACTIVE` (이미 소비 완료되었거나 폐기된 품목)는 알림 및 만료 카운트 대상에서 제외됩니다.

---

## 2. Android WorkManager 기반 로컬 알림 설계

Firebase(FCM) 등 외부 푸시 서버 의존성을 배제하고, **Android `WorkManager`만으로 안정적이고 무료인 기기 로컬 알림**을 구현합니다.

### 2.1 동작 흐름
```mermaid
sequenceDiagram
    participant WM as WorkManager (ExpiryCheckWorker)
    participant API as Backend API Server
    participant ROOM as Room Local DB
    participant NOTI as Android NotificationManager

    WM->>API: GET /households/{id}/items/expiring?within_days=7 (네트워크 가능 시)
    alt 네트워크 성공
        API-->>WM: 최신 임박/만료 품목 목록
        WM->>ROOM: 로컬 캐시 업데이트
    else 오프라인 또는 실패
        WM->>ROOM: 기존 로컬 캐시 조회 (Fallback)
    end
    WM->>WM: 사용자 알림 기준일(예: D-3, D-1, D-Day) 필터링
    alt 알림 대상 품목 존재
        WM->>NOTI: 요약 알림 발송 (딥링크: 임박 품목 탭)
    end
```

### 2.2 스케줄링 및 배터리 최적화 대응
- **자동 스케줄 등록 (Phase 15)**: 로그인/가구 진입 시 기기의 알림 설정이 켜져(`enabled = true`) 있으면 별도 설정 변경 없이도 `ExpiryCheckWorker.scheduleDaily(...)`를 자동 동기화하여 일일 검사가 누락되지 않도록 합니다.
- **실행 주기 (Phase 75)**: 하루 1회 사용자가 설정한 알림 시간(기본값: **오전 09:00**, KST)까지 초기 지연(`initialDelay`)을 계산해 **한 번 실행 작업**(`OneTimeWorkRequest`, 고유 작업 `daily_expiry_check_once`)으로 예약하고, 워커가 실행을 마칠 때마다 그 시점 기준으로 다음 날 알림 시각까지 지연을 다시 계산해 이어 예약합니다(`APPEND_OR_REPLACE` — 실행 중인 자신을 취소하지 않음).
  - 이전에는 24시간 `PeriodicWorkRequest`를 썼는데, WorkManager가 다음 주기를 실제 실행 시각부터 세어 절전(Doze) 지연이 쌓이면 09:00 → 09:40 → 10:30처럼 점점 늦어졌고, 같은 설정이면 `KEEP`이라 바로잡히지 않았습니다.
  - 검사 중 오류가 나도 실패를 삼키고(취소는 전파) 다음 날 예약은 이어 갑니다. 알림이 꺼졌거나 작업이 취소(로그아웃·알림 끄기·시각 변경)된 경우에는 다시 넣지 않습니다(`ExpiryAlertSchedule.shouldScheduleNextRun`).
  - 이전 버전이 남긴 주기 작업(`daily_expiry_check`)은 예약·다음 예약·취소 때마다 지웁니다(기존 사용자 이전).
- **예약 복구·로그아웃 정리 (Phase 100)**:
  - 매일 알림은 워커가 다음 날 작업을 스스로 이어 예약하므로, 한 번 끊기면(작업 실패·작업 기록 삭제) 설정을 바꾸거나 다시 로그인할 때까지 멈췄습니다. 이제 **앱 시작 때 로그인·가구가 있으면 예약을 다시 맞춥니다**(`MainViewModel` 시작 시 한 번, 같은 시각으로 대기 중이면 `KEEP`이라 멱등, `Phase100Policies.shouldSyncScheduleOnLaunch`).
  - 워커는 설정 읽기(`DataStore` 오류)나 끝부분 다음 예약에서 오류가 나도 실패로 끝내지 않고 로그만 남긴 뒤 `Result.success()`를 돌려줍니다. 끝부분에서 설정을 다시 읽지 못하면 처음 읽은 설정, 그마저 없으면 기본 시각(09:00)으로 다음 예약을 넣습니다(`Phase100Policies.nextRunAfterWork`).
  - **가구에서 빠진 뒤 (Phase 154)**: 알림 전 품목 동기화가 `403`(가구에서 나갔거나 내보내짐·권한 없음)이면 옛 캐시로 알리지 않고 그 가구 알림을 이번에 건너뜁니다(다음 예약은 그대로). 연결 끊김·`5xx` 등 다른 오류는 지금처럼 기기 목록으로 알립니다(`ExpirySyncSkip`).
  - 워커는 저장된 토큰이 없으면(로그아웃·세션 만료) 동기화·알림 없이 예약을 취소하고 끝냅니다. 토큰 읽기 일시 오류는 로그인 상태로 봅니다(Phase 89 `TokenStorage.hasAccessToken`).
  - 로그아웃·세션 만료 때 **알림 작업 취소를 저장소(Room) 비우기보다 먼저** 하고(그 사이 끝난 동기화가 이전 품목을 다시 쓰지 않게), 알림창에 남은 요약 알림을 지웁니다(`NotificationHelper.cancelExpirySummary`). 가구를 바꿀 때도 이전 가구 품목이 적힌 요약 알림을 지웁니다.
  - **예약 시각 올림**: 초기 지연을 분 단위로 내리면 설정 시각보다 최대 1분 일찍 실행돼, 끝난 뒤 다음 예약이 같은 날 시각으로 잡혀 한 번 더 실행됐습니다. 이제 남은 시간을 분 단위로 **올림**합니다(`ExpiryAlertSchedule.initialDelayMinutes` → `Phase100Policies.ceilMinutes`).
- **알림 시각 변경 반영 (Phase 52)**: WorkManager 주기 작업은 처음 넣은 시점을 기준으로 24시간 주기를 유지하므로, 예약 정책 `UPDATE`로는 알림 시각을 바꿔도 반영되지 않을 수 있었습니다. 예약할 때마다 예약한 시·분을 `DataStore`(`scheduled_hour`·`scheduled_minute`)에 저장하고, 다음 예약 요청에서 비교합니다.
  - 저장된 시각과 다르거나, 저장된 시각이 없거나, 대기 중인 작업이 없으면 → `REPLACE`(Phase 52–74는 `CANCEL_AND_REENQUEUE`)로 새 초기 지연(다음 `hour:minute` KST까지, 최소 1분)을 걸어 다시 예약
  - 같으면 → `KEEP`(로그인·`refreshAll`마다 호출되어도 기존 예약 유지)
  - 알림을 끄거나 로그아웃하면 작업을 취소하고 저장된 예약 시각도 지웁니다.
  - 구현: `ExpiryAlertSchedule`(지연 계산·정책 결정, 순수 함수), `ExpiryCheckScheduler`(WorkManager 호출), `ExpiryAlertFilter`(알림 대상 필터, 순수 함수)
- **최신 재고 동기화 (유령 알림 방지)**: `ExpiryCheckWorker`는 네트워크가 연결된 경우 서버의 전체 `ACTIVE` 재고를 조회해 Room 캐시를 교체(`replaceHouseholdItems`)한 뒤 알림 대상을 산출하므로, 다른 가족 구성원이 이미 소비·폐기한 품목에 대한 오알림을 방지합니다.
- **중복 알림 방지**: `DataStore`에 마지막 알림 발송 날짜(`last_notified_date`)를 저장하여, 동일 날짜에 WorkManager가 재실행되더라도 같은 요약 알림이 중복 발송되지 않도록 제어합니다. 권한이 없거나 알림이 꺼져 있어 **실제로 알림을 띄우지 못한 날은 기록하지 않습니다**(Phase 52, `NotificationHelper.showExpirySummary`가 `false` 반환). Phase 75: 앱 알림은 켜져 있어도 유통기한 채널(`expiry_alert_channel`) 중요도가 `IMPORTANCE_NONE`이면 꺼진 것으로 보고 기록하지 않으며, 로그아웃·세션 만료 때 `last_notified_date`를 지워 같은 기기에서 같은 날 다른 사용자가 로그인해도 그날 알림을 받습니다.
- **Android 13+ 권한 처리**: 로그인 완료 후 `POST_NOTIFICATIONS` 런타임 권한을 한 번 요청하고, 거부 시에도 앱 내 '임박 품목' 대시보드에서 확인할 수 있습니다.
- **알림 권한 안내 (Phase 52)**: `전체` 탭 `유통기한 알림` 설정 시트에서 알림이 켜져 있는데 알림을 보낼 수 없으면 한 줄 안내(기존 안내 배너와 같은 `ExpiringBg` 바탕·`Control` 모서리)를 보여 줍니다. 목록 행의 요약 문구는 `권한 필요`로 바뀝니다.
  | 상태 | 조건 | 안내 문구 | 버튼 |
  |---|---|---|---|
  | 요청 가능 | Android 13+ 권한 없음, 아직 요청 전이거나 다시 물을 수 있음 | `알림 권한이 없어 알림이 오지 않아요.` | `권한 허용` (권한 요청) |
  | 설정에서 차단 | 13+ 다시 묻지 않음 거부(Phase 88: 요청 결과가 "거부 + `shouldShowRequestPermissionRationale == false`"로 연달아 두 번 돌아옴), 또는 모든 버전에서 `areNotificationsEnabled() == false`, 또는 유통기한 채널만 끔(Phase 75) | `알림이 꺼져 있어요. 시스템 설정에서 켜 주세요.` | `설정 열기` (`Settings.ACTION_APP_NOTIFICATION_SETTINGS`) |
  - 알림 스위치를 켤 때 `요청 가능` 상태면 바로 권한을 요청합니다(설정 화면으로 강제 이동하지 않음).
  - 시스템 설정에서 돌아오면(`ON_RESUME`) 상태를 다시 확인해 안내를 없앱니다.
  - "다시 묻지 않음"은 첫 요청 전과 구분되지 않으므로 앱에서 권한을 요청한 적이 있는지 `SharedPreferences`(`notification_permission`)에 기록합니다.
  - **첫 거절 (Phase 88)**: 권한 창을 바깥을 눌러 닫아도 결과는 "거부 + 설명 불가"라, 예전에는 바로 `설정 열기`만 보였습니다. 이제 요청 결과마다 "설명 불가 거부" 연속 횟수를 기록하고(허용되거나 설명할 수 있으면 0), 한 번뿐이면 `권한 허용`으로 한 번 더 묻습니다. 두 번째도 같은 결과면(시스템이 대화상자를 띄우지 않음) 그때 시스템 알림 설정을 열고 이후 `설정 열기`로 안내합니다. 예전 요청 기록만 있으면 1로 봅니다(`NotificationPermissionState.afterRequestResult`·`migratedDenials`). 앱 시작 때 자동 요청의 결과도 기록하지만 자동으로 설정을 열지는 않습니다.
  - 새 화면이 아니라 기존 시트 안의 한 줄 안내라 Stitch 시안은 만들지 않았습니다.

### 2.3 알림 채널 및 메시지 포맷
- **채널 ID**: `expiry_alert_channel` (중요도: `IMPORTANCE_DEFAULT`)
- **알림 내용 예시**:
  - 단일 품목: *"⏰ 유통기한 임박: `서울우유 1L` (D-1 · 주방 냉장고 > 냉장실)"*
  - 다수 품목: *"⏰ 만료 1건, 임박 3건이 있어요 — 서울우유 1L 외 3개 품목을 확인하세요."*
- **탭 동작**: 알림 클릭 시 앱의 **임박/만료 품목 필터 화면**으로 바로 이동(Deep Link). Phase 75: Activity가 처음 생성될 때(`savedInstanceState == null`)만 처리하고, 최근 앱 목록에서 다시 연 경우(`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`)는 무시하며, 처리 후 Intent extra를 지워 화면 회전 시 다시 이동하지 않습니다(`ExpiryNotificationLaunch`). Phase 100: 알림 Intent에 `FLAG_ACTIVITY_SINGLE_TOP`을 더해 앱이 열려 있을 때 알림을 누르면 화면을 없애고 다시 만들지 않고(입력 중이던 시트 유지) 기존 화면의 `onNewIntent`에서 같은 판단으로 냉장고 탭의 `임박` 필터를 엽니다(열 때마다 요청 번호를 올려 이미 열려 있던 화면에서도 다시 적용, `ExpiryNotificationLaunch.nextOpenRequest`).

### 2.4 사용자 커스텀 설정 (기기 로컬 저장)
- 알림 켜기/끄기 스위치
- 알림 기준 일수 선택 (기본 `D-3`, 선택지: 1일 / 3일 / 5일 / 7일 전)
- 알림 희망 시간 설정 (기본 오전 09:00)
- 만료된 품목 재알림 포함 여부 (기본 ON)
- **설정 저장 (Phase 93)**: 화면이 들고 있던 이전 값으로 덮어쓰지 않도록, 설정 변경은 DataStore `edit` 안에서 지금 저장된 값을 읽어 바꾸는 변환(`NotificationPreferences.updateSettings { it.copy(...) }`)으로 저장합니다. 기준일·시각을 빠르게 연달아 바꿔도 앞의 변경이 사라지지 않습니다. 저장에 실패하면(`IOException`) 앱을 끝내지 않고 `알림 설정을 저장하지 못했어요. 잠시 후 다시 시도해 주세요.`를 보여 주며, 누를 때마다 뜨던 `알림 설정을 저장했습니다.` 스낵바는 없앴습니다(바뀐 선택이 화면에 바로 보임). 기준일·시각 칩은 줄바꿈 배치(`FlowRow`)라 큰 글씨에서도 잘리지 않습니다.

---

## 변경 이력
- **2026-12-25**: Phase 236 반영 — 알림 시각에 오전 7시·오후 8시 추가(7·8·9·정오·18·20시)(`FamilyAndSettingsScreen.kt`, `Phase236Policies.kt`).
- **2026-12-25**: Phase 214 반영 — 품목이 둘 이상인 알림을 펼치면 품목별 줄(기한이 빠른 순 5줄, 넘으면 `외 N개`). 잠금 화면 공개 버전은 그대로(`ExpiryNotificationText.kt`, `NotificationHelper.kt`).
- **2026-12-24**: Phase 205 반영 — 알림 작업이 동기화를 기다리는 사이 가구가 바뀌었거나 세션이 끝났으면 알리지 않음, 알림 예약을 차례로 처리(`ExpiryCheckWorker.kt`, `Phase154Policies.kt`, `MainViewModel.kt`).
- **2026-12-24**: Phase 188 반영 — 알림으로 `임박` 목록을 여는 요청 번호를 시각으로 만들어, 앱이 꺼졌다 다시 만들어져도 새 알림이 필터를 켬(`ExpiryNotificationLaunch.kt`).
- **2026-12-24**: Phase 184 반영 — 지난 품목 하나만 알릴 때 제목을 `유통기한 지남`으로(`ExpiryNotificationText.kt`).
- **2026-12-18**: Phase 154 반영 — 알림 작업의 품목 동기화가 `403`이면 그 가구 알림을 이번에 건너뜀(옛 캐시로 알리지 않음, 2.2절). (`android/app/src/main/java/com/fridge/manager/core/notification/ExpiryCheckWorker.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase154Policies.kt`)
- **2026-12-15**: Phase 100 반영 — 앱 시작 때 로그인·가구가 있으면 알림 예약 다시 맞춤, 워커 끝부분 오류에도 다음 예약 유지·성공 반환, 토큰이 없으면 워커가 예약 취소 후 종료, 로그아웃 시 작업 취소를 저장소 비우기보다 먼저·요약 알림 지우기(가구 전환 포함), 알림을 누르면 열린 화면 재사용(`SINGLE_TOP`·`onNewIntent`), 예약 지연 분 단위 올림(2.2·2.3절). 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/core/notification/`, `android/app/src/main/java/com/fridge/manager/domain/notification/Phase100Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`)
- **2026-12-15**: Phase 93 반영 — 알림 설정을 저장소 안에서 지금 값에 변환으로 적용(연속 변경 덮어쓰기 방지), 저장 오류(`IOException`) 시 안내만 하고 종료하지 않음, 변경마다 띄우던 저장 스낵바 제거, 기준일·시각 칩 줄바꿈 배치(2.4절). (`android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`)
- **2026-12-15**: Phase 88 반영 — 알림 권한 창을 바깥을 눌러 닫은 첫 거절은 `설정 열기` 대신 한 번 더 `권한 허용`으로 요청, 요청 결과가 연달아 "거부 + 설명 불가"면 시스템 알림 설정을 열고 `설정 열기`로 안내. 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/domain/notification/NotificationPermissionState.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/NotificationPermissions.kt`, `android/app/src/main/java/com/fridge/manager/ui/components/NotificationPermissionNotice.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-15**: Phase 75 반영 — 24시간 주기 작업 대신 한 번 실행 작업으로 예약하고 워커가 끝날 때마다 다음 KST 알림 시각을 다시 계산(절전 지연 누적 방지, 이전 주기 작업 정리), 유통기한 채널만 끈 경우도 꺼짐으로 판단, 로그아웃 시 `last_notified_date` 삭제, 알림으로 연 화면은 처음 생성될 때만 `임박` 목록으로 이동. 실기기 확인은 미실시. (`android/app/src/main/java/com/fridge/manager/core/notification/`, `android/app/src/main/java/com/fridge/manager/domain/notification/`, `android/app/src/main/java/com/fridge/manager/core/datastore/NotificationPreferences.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`)
- **2026-12-14**: Phase 52 반영 — 알림 시각을 바꾸면 예약한 시·분을 비교해 바뀐 경우에만 `CANCEL_AND_REENQUEUE`로 다시 예약(같으면 `KEEP`), 알림 설정 시트에 권한 상태 안내·`권한 허용`/`설정 열기` 버튼, 알림을 보내지 못한 날은 `last_notified_date` 미기록. 실기기 확인은 미실시(KVM 없음). (`android/app/src/main/java/com/fridge/manager/core/notification/`, `android/app/src/main/java/com/fridge/manager/domain/notification/`, `android/app/src/main/java/com/fridge/manager/ui/components/NotificationPermissionNotice.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`)
- **2026-12-09**: Phase 25 백엔드 Rust 전환에 따라 시퀀스 다이어그램의 서버 참여자 명칭을 `Backend API Server`로 변경(동작·API 변경 없음).
- **2026-12-05**: Phase 15 반영 — 앱 진입 시 `ExpiryCheckWorker` 자동 스케줄링, Android 13+ `POST_NOTIFICATIONS` 런타임 권한 요청, `ExpiryCheckWorker` 전체 `ACTIVE` 재고 동기화(유령 알림 방지), `includeExpired` 설정 토글 명세 보완.
