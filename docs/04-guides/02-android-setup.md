# 02. Android 앱 개발 가이드 (Kotlin + Compose + Room + WorkManager)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-15  
> **관련 문서**: [전체 시스템 아키텍처](../02-architecture/01-system-architecture.md), [유통기한 로컬 알림 명세](../03-features/03-expiry-notification.md)

---

## 1. 권장 Android 기술 스택

| 영역 | 기술 / 라이브러리 | 용도 |
|---|---|---|
| 언어 / 빌드 | Kotlin 2.x, Gradle (Kotlin DSL + Version Catalog `libs.versions.toml`) | 최신 Kotlin 표준 및 의존성 일원화 |
| UI | Jetpack Compose (Material 3), Navigation Compose | 선언형 UI 및 화면 전환 |
| DI | Hilt (`dagger-hilt`) | 의존성 주입 및 `HiltWorker` 연동 |
| 비동기 | Kotlin Coroutines + Flow | 비동기 API 호출 및 Room 리액티브 스트림 |
| 네트워크 | Retrofit2 + OkHttp3 + Kotlinx Serialization | REST API 통신 및 JWT 자동 갱신 |
| 로컬 DB / 설정 | Room, Jetpack DataStore (Preferences) | 오프라인 캐시 및 알림 사용자 설정 저장 |
| 백그라운드 | WorkManager (`androidx.work`) | 주기적 유통기한 체크 및 로컬 알림 |
| 자체 인증 | 백엔드 아이디·비밀번호 + 가족 등록코드 + JWT | 2인 가족 전용 자체 로그인 및 자동 갱신 |

---

## 2. 권장 패키지 구조 (Clean Architecture + MVVM)

```text
app/src/main/java/com/fridge/manager/
├── core/
│   ├── network/          # Retrofit, AuthInterceptor, TokenAuthenticator
│   ├── database/         # AppDatabase (Room), DAOs, Entities
│   ├── datastore/        # TokenStorage, NotificationPreferences
│   └── notification/     # NotificationHelper, ExpiryCheckWorker (WorkManager)
├── domain/
│   ├── model/            # Household, StorageLocationNode, FoodItem, ActivityLog
│   ├── repository/       # Repository Interfaces
│   └── usecase/          # BuildLocationTreeUseCase, CalculateDDayUseCase 등
├── data/
│   ├── remote/           # API Service Interfaces, DTOs
│   ├── mapper/           # DTO <-> Entity <-> Domain 변환
│   └── repository/       # Repository Implementations (Remote + Room 캐시 전략)
└── ui/
    ├── theme/            # Material 3 Color, Typography
    ├── navigation/       # NavGraph, DeepLink 경로 정의
    ├── auth/             # 로그인 & 가구 온보딩 화면
    ├── home/             # 대시보드 (임박/만료 요약, 최근 이력)
    ├── locations/        # 자유 트리 보관 장소 탐색기 & 편집기
    ├── items/            # 품목 목록, 상세, 등록/수정 폼
    ├── family/           # 구성원 관리, 초대 코드 공유, 변경 이력
    └── settings/         # 로컬 알림 시간/기준일 설정
```

---

## 3. Room 로컬 캐시 및 동기화 전략

- **Single Source of Truth (읽기)**: UI는 Room의 `Flow<List<ItemEntity>>`를 구독하여 화면 진입 시 즉시 데이터를 표시합니다.
- **네트워크 갱신**: 화면 진입 또는 Pull-to-Refresh 시 백엔드 API(Phase 25부터 Rust 서버)에서 최신 데이터를 받아 Room을 트랜잭션으로 갱신(`@Transaction` upsert/replace)합니다.
- **쓰기 작업**: 품목 등록/수정/소비/폐기는 서버 API 성공 후 응답 결과를 Room에 즉시 반영하여 데이터 일관성을 유지합니다.
- **Phase 120 사진 캐시**: 품목 사진은 사진 전용 `OkHttpClient`(`@Named("media")`, 메인 클라이언트에서 파생해 연결 풀·인증·DNS 공유)의 HTTP 디스크 캐시(`cacheDir/http`, 50MB)에 남습니다. 서버 `/media` 응답의 `Cache-Control: private, max-age=3600`을 따르므로 1시간 안에는 다시 받지 않습니다(OkHttp 캐시는 기기 전용이라 `private` 응답도 저장). JSON API 응답은 캐시하지 않습니다(메인 클라이언트에는 캐시 없음). 사진은 표시 크기(목록 48dp·수정 시트 72dp·상세 화면 너비×190dp)에 맞춰 `inSampleSize`로 디코딩하고, 메모리 캐시(16MB)는 주소+크기를 열쇠로 씁니다. 화면에서 사라진 행의 요청은 취소하고, 4xx·디코딩 실패 주소는 5분 동안 다시 요청하지 않습니다. 로그아웃 때 메모리·디스크 캐시와 실패 기억을, 가구 전환 때 메모리 캐시와 실패 기억을 비웁니다.
- **Phase 120 DNS 대체 순서(`ResilientDns`)**: 시스템 DNS가 실패하면 마지막 정상 주소(24시간 유효)를 바로 쓰고 DoH(1.1.1.1·8.8.8.8)는 백그라운드 갱신(호스트별 1분에 한 번)에만 씁니다. 기억한 주소가 없을 때만 DoH 두 곳을 동시에(각 2초, 최대 2.5초 대기) 묻습니다. SharedPreferences는 IP 묶음이 바뀌었거나 저장 시각이 12시간보다 오래됐을 때만 씁니다.
- **Phase 120 백그라운드**: 화면 상태는 `collectAsStateWithLifecycle()`(`androidx.lifecycle:lifecycle-runtime-compose` 2.8.7)로 앱이 보일 때만 수집하고, 연결이 돌아왔을 때의 동기화는 앱이 보일 때만 실행합니다(보이지 않는 동안 다시 연결되면 다음 화면 복귀 때 한 번). Room 목록 변환(D-day·사진 주소)은 `Dispatchers.Default`에서 합니다.
- **Phase 138 약한 네트워크 쓰기**: 생성 요청(품목 등록·묶음 추가·묶음 일부 개봉·장보기 추가·장소 추가)은 제출마다 만든 UUID를 `Idempotency-Key` 머리글로 보내고, 같은 내용으로 다시 시도하면 같은 키를 씁니다(등록 탭은 초안, 창은 뷰모델 `SubmissionKeyStore`, 성공하면 지움 — 서버는 Phase 137에서 처음 응답을 돌려줌, `409 IDEMPOTENCY_IN_PROGRESS`는 `앞선 요청을 처리하고 있어요` 안내). 등록 다시 시도는 같은 사진이면 첫 시도에 올린 사진 키를 그대로 씁니다. 메인 `OkHttpClient`는 호출 전체 시간 제한 `callTimeout(45초)`(사진 전용 클라이언트는 `0`으로 풀고 APK 내려받기 클라이언트는 따로 만들어 영향 없음). 기기가 오프라인이면 상단 띠 `오프라인 — 변경 사항이 저장되지 않아요`를 보이고 주요 쓰기는 보내지 않고 바로 오프라인 안내(장보기 구매 체크 대기열은 그대로). 서버 문구 없는 `5xx`는 `서버에 일시적인 문제가 있어요`, 생성 요청의 `504`는 `저장됐을 수 있어요`. 수량·소비·폐기·이동·장보기·카테고리·장소 삭제는 진행 중 버튼을 막고, 연결 오류면 스낵바 `다시 시도`로 같은 동작을 다시 실행합니다.

---

## 4. 빌드 환경 및 보안 설정

- `local.properties`에 아래 민감 키를 보관하고 `BuildConfig`로 주입합니다 (루트 `.gitignore`에 `android/local.properties`, `android/.gradle/`, `android/.kotlin/`을 등록해 Git 커밋을 원천 차단):
  ```properties
  API_BASE_URL=https://myfridges.duckdns.org/api/v1/
  ```
- **최소 지원 SDK**: `minSdk = 26` (Android 8.0, Notification Channel 및 `java.time` 기본 지원), `targetSdk = 36`·`compileSdk = 36` (Phase 21.1, `android/app/build.gradle.kts`).
- **빌드 유형별 네트워크 보안 (`network_security_config.xml`)**:
  - `AndroidManifest.xml`에서 전역 `android:usesCleartextTraffic="true"`를 제거합니다.
  - `src/main/res/xml/network_security_config.xml`에서 `cleartextTrafficPermitted="false"`로 평문 HTTP를 차단하며, **Debug/Release 모두 HTTPS만 허용**합니다(debug 예외 없음). 개발 중에도 HTTPS 서버(도메인 + Caddy 자동 인증서) 또는 신뢰 가능한 인증서를 사용하는 터널을 `API_BASE_URL`로 지정해야 합니다.
- **클라우드/ADB 백업 및 Android 12+ D2D 전송 차단 (`data_extraction_rules.xml`, `backup_rules.xml`)**:
  - `AndroidManifest.xml`에서 `android:allowBackup="false"`, `android:dataExtractionRules="@xml/data_extraction_rules"`, `android:fullBackupContent="@xml/backup_rules"`를 함께 지정하여 인증 토큰 저장소(`auth_prefs.preferences_pb`), Keystore 연계 데이터 및 로컬 Room DB(`fridge_manager.db`)가 클라우드 자동 백업·`adb backup`·기기 간 직접 전송(D2D)으로 추출되지 않도록 차단합니다.
- **Keystore AES-256-GCM 토큰 암호화 (`TokenCipher`)**:
  - 암호화 실패 시 평문 저장으로 폴백하지 않고, 재시도까지 실패하면 `TokenEncryptionException`을 발생시킵니다. `TokenAuthenticator`는 저장 실패 시 로컬 토큰을 정리하고 재인증을 유도합니다.
  - **Phase 89**: 액세스·리프레시 토큰은 `TokenCipher.encryptAll()`로 키 하나에 함께 암호화합니다. 실패하면 키를 지우지 않고 한 번 다시 시도하고, 키가 정말 깨졌을 때(`UnrecoverableKeyException`·`InvalidKeyException`)만 키를 새로 만들어 둘 다 다시 암호화합니다. 복호화(`decryptResult()`)는 값·영구 무효·일시 오류로 나누고, 일시 오류는 `TokenStorage`가 짧게 다시 시도한 뒤에도 실패하면 `TokenUnavailableException`(토큰 없음과 구분)을 던집니다. 복호화는 입출력 스레드에서 하고 같은 암호문은 메모리에 캐시합니다. DataStore(`auth_prefs`·`notification_prefs`·`ai_menu_prefs`)는 손상 시 빈 설정으로 바꿉니다(`ReplaceFileCorruptionHandler`).
- **로그아웃 시 완전한 세션·로컬 데이터 정리**:
  - 로그아웃 시 ① 서버 `POST /api/v1/auth/logout` 호출로 Refresh Token 폐기 → ② 로컬 `TokenStorage.clear()` → ③ Room DB(`items`, `storage_locations`) 전체 초기화(`clearAllTables`) → ④ `ExpiryCheckWorker.cancel()`을 순차 수행하여 다중 계정 전환 시 이전 사용자 데이터 잔류 및 알림 오발송을 방지합니다.
- **네트워크 디버그 로그 마스킹 및 R8/ProGuard 규칙 (`proguard-rules.pro`)**:
  - `BuildConfig.DEBUG`에서 `HttpLoggingInterceptor`를 사용할 때 `redactHeader("Authorization")`을 설정해 Logcat에 JWT가 평문 출력되지 않도록 마스킹합니다.
  - `release` 빌드(`isMinifyEnabled = true`) 시 난독화로 인한 런타임 크래시를 방지하기 위해 `android/app/proguard-rules.pro`에 `kotlinx.serialization`(`@Serializable` DTO) 및 `Retrofit2` 인터페이스 Keep 규칙을 명시합니다.

---

## 5. GitHub Actions Release APK 자동 서명 및 OCI 서버 배포

`.github/workflows/deploy-android-apk.yml` 워크플로우를 통해 GitHub Actions에서 단위 테스트, Release APK 서명 빌드, `apksigner` 서명 검증, **기존 OCI 서버(`myfridges.duckdns.org`) 자동 배포**를 수행합니다. (네이버 MYBOX 업로드는 `NAVER_MY_BOX`가 설정된 경우에만 동작하는 선택적 미러입니다.)

### 5.1 Release 키스토어 생성 및 Base64 인코딩

로컬에서 1회 생성한 뒤, 키스토어 파일(`*.jks`, `*.keystore`, `*.p12`)은 `.gitignore`에 의해 Git 커밋이 차단되므로 Base64 문자열로 변환해 GitHub Secrets에 등록합니다.

```bash
keytool -genkeypair -v \
  -keystore release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias fridge-manager
```

- **Windows (PowerShell) Base64 변환**:
  ```powershell
  [Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks")) | Set-Clipboard
  ```
- **macOS / Linux Base64 변환**:
  ```bash
  base64 -i release.jks | tr -d '\n'
  ```

### 5.2 GitHub Repository Secrets 설정

| 이름 | 필수 여부 | 설명 |
|---|---|---|
| `ANDROID_KEYSTORE_BASE64` | **필수** | `release.jks`를 Base64로 인코딩한 문자열 |
| `ANDROID_KEYSTORE_PASSWORD` | **필수** | 키스토어 비밀번호 (`storePassword`) |
| `ANDROID_KEY_ALIAS` | **필수** | 키 별칭 (예: `fridge-manager`) |
| `ANDROID_KEY_PASSWORD` | **필수** | 키 비밀번호 (`keyPassword`) |
| `OCI_HOST` | **필수** | OCI Compute VM 공인 IP (`deploy-server.yml`과 공용) |
| `OCI_USER` | **필수** | OCI VM SSH 사용자 (`deploy-server.yml`과 공용) |
| `OCI_SSH_KEY` | **필수** | OCI VM SSH 개인키 (`deploy-server.yml`과 공용, 만료 없음) |
| `OCI_APP_DIR` | 선택 | VM 내 저장소 경로 (미설정 시 `$HOME/refrigerator_manger`) |
| `ANDROID_API_BASE_URL` | 선택 | Release APK에 주입할 API URL (미설정 시 `https://myfridges.duckdns.org/api/v1/`) |
| `NAVER_MY_BOX` | 선택 | 설정 시 네이버 MYBOX에도 미러 업로드 (180일 만료 시에도 OCI 배포는 정상 진행) |
| `NAVER_MYBOX_FOLDER_NAME` | 선택 | MYBOX 루트에 생성/사용할 폴더명 (미설정 시 `FridgeManager-APK`) |
| `NAVER_MYBOX_FOLDER_ID` | 선택 | 특정 MYBOX 폴더 `resourceId` 직접 지정 (`NAVER_MYBOX_FOLDER_NAME`보다 우선) |

### 5.3 OCI 서버 인증 기반 APK 제공 (`server/app/api/routers/releases.py`)

- **비인증 정적 서빙 제거**: `server/Caddyfile` 및 `server/compose.prod.yml`의 비인증 `/releases/` 정적 파일 서빙을 제거하고, `/api/v1/health` 응답에서 `android_download_url`을 완전히 제외하여 외부 비인가자가 APK 경로를 열람·다운로드할 수 없도록 차단합니다.
- **인증 기반 엔드포인트**:
  - 최신 버전 메타데이터 + SHA-256: `GET /api/v1/releases/android/latest` (`Authorization: Bearer <access_token>` 필수, Rate Limit 적용)
  - 최신 APK 다운로드: `GET /api/v1/releases/android/latest.apk` (`Authorization: Bearer <access_token>` 필수, `Cache-Control: private, no-store`, 경로 순회 차단)

### 5.4 워크플로우 동작 요약 및 업데이트 정책 (`ENABLE_IN_APP_APK_UPDATER`)

1. **트리거**: `main` 브랜치에 `android/**`, `.github/workflows/deploy-android-apk.yml`, `scripts/upload_to_mybox.py` 변경이 push되거나 `v*` 태그가 push될 때, 또는 `workflow_dispatch` 수동 실행 시 동작합니다.
2. **테스트 및 서명 빌드**:
   - `scripts/tests` 파이썬 단위 테스트 및 `gradle -p android testDebugUnitTest` 실행
   - `ANDROID_KEYSTORE_BASE64`를 임시 파일(`${{ runner.temp }}/release-keystore.jks`)로 복원해 `assembleRelease` 서명 빌드 후 `apksigner verify --print-certs`로 서명 검증 (완료/실패 무관하게 임시 키스토어 즉시 삭제)
3. **Release APK 에뮬레이터 스모크 게이트 (배포 차단 방어선)**:
   - GitHub Runner 에뮬레이터에서 실제 서명된 Release APK를 `adb install -r`로 설치 및 실행(`am start -W`)합니다.
   - 프로세스 생존, Logcat `FATAL EXCEPTION`/`ANR` 0건, UI 정상 렌더링을 검증하며, 실패 시 OCI 배포를 중단합니다.
4. **OCI 서버 배포 및 `latest` 자동 승격 (스모크 게이트 통과 시)**:
   - `scp`로 서명된 `fridge-manager-v{versionName}-b{versionCode}.apk`를 OCI VM `server/releases/`에 업로드하고 `latest.json`(`sha256` 포함)을 갱신합니다.
   - 최근 5개 버전만 유지하도록 구버전 APK를 자동 정리합니다(`latest.json`이 가리키는 파일은 프리뷰 배포가 이어져도 남김).
   - **Phase 105**: 릴리스 빌드는 예외 클래스 이름을 난독화하지 않습니다(`proguard-rules.pro`의 `-keepnames class * extends java.lang.Throwable`, 진단 보고·연결 확인 문구용). 워크플로는 R8 `mapping.txt`를 `mapping-v<버전>-b<코드>` 산출물로 90일 보관합니다(직접 배포 APK의 기록을 되돌릴 때 사용, AAB는 Play에 매핑 포함).
   - **Phase 95**: 워크플로는 동시 실행 그룹(`android-apk-deploy`, 진행 중 배포는 취소하지 않고 차례로)으로 돌고, VM에 이미 더 높은 versionCode의 `latest.json`이 있으면 최신 정보를 바꾸지 않습니다. `latest.json`의 `latestFileName`은 덮어쓰지 않는 버전별 파일을 가리켜, 정보를 받은 뒤 새 배포가 끝나도 해시가 맞는 파일을 받을 수 있습니다(고정 이름 `fridge-manager-latest.apk`는 웹 내려받기용으로 유지). VM 배포를 Google Play 업로드보다 먼저 해, VM 단계에서 실패한 배포를 재실행해도 같은 versionCode를 Play가 거절하기 전에 VM 배포가 끝납니다. versionName은 직접 입력·태그·기본값 모두 `^[0-9A-Za-z][0-9A-Za-z._-]{0,31}$`만 허용합니다(서버 APK 파일 이름 규칙과 같음, Phase 98). 서버는 versionCode가 1~2,100,000,000 밖이거나 불린이면 최신 버전 정보가 없는 것으로 봅니다.
5. **업데이트 안내 및 보안 검증 (`InAppApkUpdater`)**:
   - **Play 배포 기본 모드 (`BuildConfig.ENABLE_IN_APP_APK_UPDATER = false`)**: Google Play 정책 준수를 위해 앱 내 APK 자가 다운로드를 비활성화하고, 새 버전 감지 시 **`Google Play로 이동`** 버튼을 제공합니다.
   - **사이드로드 전용 빌드 (`-PENABLE_IN_APP_APK_UPDATER=true`)**: 로그인 후 인증된 `/api/v1/releases/android/latest`에서 메타데이터를 받아 리다이렉트가 비활성화된 전용 `OkHttpClient`로 다운로드하며, **API 호스트·`/api/v1/releases/` 경로 고정, 100MB 용량 상한, SHA-256 상수시간 무결성 검증, `PackageManager` 패키지명·서명 인증서 일치 검증**을 모두 통과한 경우에만 설치를 실행합니다(브라우저 폴백 제거).
   - **Phase 77**: 다운로드가 `401`(마지막 API 호출 뒤 액세스 토큰 만료)이면 API 클라이언트와 같은 갱신 경로(`TokenRefresher`, 같은 잠금)로 한 번 갱신해 재시도하고, 갱신할 수 없으면 다시 로그인하라고 안내합니다. 다운로드 중 다시 누르면 무시하고, 앞선 실행에서 남은 APK는 앱 시작 때 지웁니다(이번 실행에서 다운로드 중·설치 대기면 건너뜀). 최소 버전보다 낮으면 최신 버전 코드가 비어 있어도 강제 업데이트로 안내합니다(표시 버전은 최소 버전 코드).
   - **Phase 96**: 강제 업데이트인데 최신 버전이 없거나 최소 버전보다 낮으면(받아도 다시 강제 업데이트가 뜸) 내려받기 주소를 주지 않고, 사이드로드 빌드의 강제 업데이트 창은 `필요한 새 버전을 준비하고 있어요…` 안내와 `다시 확인` 버튼만 보여 줍니다(사용은 계속 막음, Play 빌드는 `Google Play로 이동` 유지). 받은 APK는 서명 검증과 함께 `longVersionCode`가 안내된 versionCode와 같고 현재 버전보다 높아야 설치로 넘어가며, 아니면 파일을 지우고 사유를 보여 줍니다. 내려받기는 화면이 아니라 업데이트 관리자(싱글턴)가 가진 `SupervisorJob + Dispatchers.IO` 범위에서 실행돼 회전에도 이어지고 화면은 `state`만 구독합니다. 취소되면(`cancelDownload()`) 진행 중인 요청을 끊고 받던 파일을 지웁니다. 실패 뒤 `다시 시도`는 업데이트 정보를 다시 받아 새 주소·해시로 내려받습니다. 매니페스트에 `REQUEST_INSTALL_PACKAGES`는 Play 정책상 넣지 않습니다.
6. **백업 및 선택적 MYBOX 미러**:
   - GitHub Actions Artifact에 14일간 백업하고, `NAVER_MY_BOX` 시크릿이 있는 경우 `scripts/upload_to_mybox.py`로 미러 업로드를 시도합니다(`continue-on-error: true`).
7. **Google Play 내부 테스트(Internal Testing) `.aab` 배포 (Phase 21)**:
   - 고유 `applicationId`(`com.mjcode.fridgemanager`) 및 Play 정책 준수(`REQUEST_INSTALL_PACKAGES` 제거) 상태로 서명된 `bundleRelease`(`.aab`)를 함께 빌드하고 Actions Artifact(`fridge-manager-v{versionName}-b{versionCode}.aab`)로 업로드합니다.
   - **최초 1회 수동 등록**: Google Play Console에서 새 앱(`우리집 냉장고`) 생성 후 **테스트 > 내부 테스트**에 첫 `.aab`를 업로드하고 가족 이메일을 테스터로 등록합니다.
   - **이후 100% 자동 업로드**: Google Cloud / Play Console에서 서비스 계정 JSON 키를 발급받아 GitHub Repository Secret `PLAY_SERVICE_ACCOUNT_JSON`에 등록하면, 스모크 게이트 통과 시 `r0adkll/upload-google-play@v1`가 자동으로 `track: internal`에 새 버전을 출시합니다.
   - 삼성 `보안 위험 자동 차단` / `Play 프로텍트` 경고 없이 Play 스토어에서 자동 업데이트되며, 정기 업로드로 Google Play 개발자 계정 휴면 폐쇄도 예방됩니다.

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-12-24 | Phase 199 — 강제 업데이트로 막힌 상태에서 앱이 다시 보이면 서버를 다시 확인(최소 버전을 내리면 앱을 껐다 켜지 않아도 풀림) | `MainViewModel.kt` |
| 2026-12-24 | Phase 190 — 강제 업데이트로 연결 확인이 실패해도 업데이트 창을 띄움(앱을 새로 켠 경우 포함), 닫은 선택 업데이트는 같은 버전에서 다시 띄우지 않음 | `MainViewModel.kt` |
| 2026-12-15 | Phase 138 — 생성 요청 `Idempotency-Key`(같은 제출은 같은 키, 등록 다시 시도는 올린 사진 키 재사용), 메인 클라이언트 `callTimeout` 45초(사진·APK 클라이언트 제외), 오프라인 상단 띠·쓰기 바로 안내, `5xx`·생성 `504` 문구, 품목 동작 진행 중 막기·연결 오류 `다시 시도`, `냉장고에 넣기` 시간 초과 동기화, 카테고리·장소 삭제 `404` 성공, AI 추천 요청 시간 초과 뒤 진행 중 작업 이어 보기 | `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ApiService.kt`, `android/app/src/main/java/com/fridge/manager/core/network/NetworkErrorMessages.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase138Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt` |
| 2026-12-15 | Phase 130 — 접근성: 버튼·입력 행 최소 높이(큰 글꼴 잘림 방지), 상태·탐색 표시줄 `SystemBarStyle.light`(시스템 다크 모드에서도 어두운 아이콘), 카테고리 칩 글자 기본·보조 글자색, 글꼴 1.3배 이상 목록 행 배지·칩 다음 줄, 체크·라디오 행 토글·선택 역할, 장소 탭·칩 선택 상태, 하단 탭 알림 점 상태 설명·글자 한 줄, 입력란 이름, 구역 제목·48dp 누름 영역 | `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase130Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/InventoryScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AddItemScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/ShoppingListScreen.kt` |
| 2026-12-15 | Phase 125 — APK 배포 워크플로는 main 또는 main에 포함된 `v*` 태그에서만 실행(다른 브랜치 수동 실행은 건너뜀), 작업 시간 제한 60분, 서명 비밀번호는 환경 변수로만 전달, VM 배포 직후 SSH 키 삭제 | `.github/workflows/deploy-android-apk.yml` |
| 2026-12-15 | Phase 122 — 최소 지원 SDK 항목의 `targetSdk`를 실제 값 36으로 맞춤(Phase 21.1부터 36, 문서만) | `android/app/build.gradle.kts` |
| 2026-12-15 | Phase 121 — 초대 코드 민감 클립(플랫폼 `ClipboardManager`·`EXTRA_IS_SENSITIVE`), 외부 링크 `http`→`https`, 영상 플레이어 페이지 이동 YouTube 도메인만·그 밖은 외부 브라우저, 로그아웃 상태 인증 화면 `FLAG_SECURE`, 유통기한 알림 `VISIBILITY_PRIVATE`·공개 버전, 릴리스 R8 `android.util.Log` v·d·i·w 제거 규칙 | `android/app/proguard-rules.pro`, `android/app/src/main/java/com/fridge/manager/core/clipboard/SensitiveClipboard.kt`, `android/app/src/main/java/com/fridge/manager/core/network/UrlSafety.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/Phase121Policies.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/AuthOnboardingScreen.kt`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuPhase23Components.kt`, `android/app/src/main/java/com/fridge/manager/core/notification/NotificationHelper.kt` |
| 2026-12-15 | Phase 120 — 사진 전용 OkHttp 클라이언트 HTTP 디스크 캐시(50MB)·표시 크기 디코딩·요청 취소·실패 주소 5분 기억·로그아웃/가구 전환 캐시 비움, DNS 실패 시 기억한 주소 먼저·DoH 백그라운드 갱신·동시 조회·바뀔 때만 저장, `lifecycle-runtime-compose` 추가·수명 주기 인식 수집·다시 연결 동기화는 보일 때만, 목록 변환 `Dispatchers.Default`, 크기 모르는 APK 진행 갱신 간격 | `android/app/src/main/java/com/fridge/manager/core/di/AppModule.kt`, `android/app/src/main/java/com/fridge/manager/core/media/RemoteImageCache.kt`, `android/app/src/main/java/com/fridge/manager/core/media/RemoteImageLoader.kt`, `android/app/src/main/java/com/fridge/manager/core/network/ResilientDns.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt`, `android/app/src/main/java/com/fridge/manager/ui/main/MainViewModel.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/core/update/InAppApkUpdater.kt`, `android/gradle/libs.versions.toml` |
| 2026-12-15 | Phase 105 — 예외 이름 유지 규칙, R8 매핑 산출물 90일 보관 | `android/app/proguard-rules.pro`, `.github/workflows/deploy-android-apk.yml` |
| 2026-12-15 | Phase 96 — 최신 버전이 최소 버전보다 낮으면 내려받기 없이 준비 중 안내·`다시 확인`, 받은 APK versionCode 확인, 내려받기를 업데이트 관리자 범위에서 실행·취소 시 요청 취소·받던 파일 삭제, `다시 시도` 때 정보 다시 받기 | `android/app/src/main/java/com/fridge/manager/core/update/InAppApkUpdater.kt`, `android/app/src/main/java/com/fridge/manager/core/update/Phase96Policies.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt` |
| 2026-12-15 | Phase 95 — APK 배포 동시 실행 그룹·낮은 versionCode면 최신 정보 유지, VM 배포를 Play 업로드보다 먼저, `latestFileName`을 버전별 파일로·가리키는 파일 정리 제외, `version_name` 형식 검사, 서버 versionCode 범위 검사 | `.github/workflows/deploy-android-apk.yml`, `server/src/routes/releases.rs` |
| 2026-12-15 | Phase 89 — 토큰 함께 암호화·일시 오류에 키 삭제 안 함, 복호화 결과 3분류·일시 오류 재시도·암호문 캐시, DataStore 손상 시 빈 설정 | `android/app/src/main/java/com/fridge/manager/core/datastore/TokenCipher.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenStorage.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/TokenReadPolicy.kt`, `android/app/src/main/java/com/fridge/manager/core/datastore/DataStoreCorruption.kt` |
| 2026-12-15 | Phase 77 — APK 다운로드 401이면 공용 갱신 경로로 한 번 갱신 후 재시도, 다운로드 중복 요청 무시·남은 APK 정리, 강제 업데이트 여부 먼저 판단 | `android/app/src/main/java/com/fridge/manager/core/update/InAppApkUpdater.kt`, `android/app/src/main/java/com/fridge/manager/data/repository/FridgeRepository.kt`, `android/app/src/main/java/com/fridge/manager/MainActivity.kt` |
| 2026-12-09 | Phase 25 백엔드 Rust 전환 반영 — 네트워크 갱신 설명의 서버 명칭 갱신(REST 계약 동일, 앱 변경 없음) | `docs/04-guides/02-android-setup.md` |
| 2026-12-07 | Phase 22 보안 하드닝 — `ENABLE_IN_APP_APK_UPDATER=false` 기본 전환, `InAppApkUpdater` 호스트·경로·SHA-256·패키지/서명 검증, `TokenCipher` 평문 폴백 제거, `data_extraction_rules.xml`·`backup_rules.xml` D2D/백업 차단, 외부 URL 스킴 검증 | `android/app/build.gradle.kts`, `AndroidManifest.xml`, `res/xml/`, `TokenCipher.kt`, `InAppApkUpdater.kt`, `FridgeRepository.kt`, `MainActivity.kt`, `TodayMenuScreen.kt` |
| 2026-12-06 | Phase 21.1 — Google Play API 36 필수 정책 대응(`compileSdk`/`targetSdk = 36`) 및 `debugSymbolLevel = "SYMBOL_TABLE"` 적용 | `android/app/build.gradle.kts`, `docs/01-planning/02-roadmap.md`, `docs/04-guides/02-android-setup.md` |
| 2026-12-06 | Phase 21 — Google Play 내부 테스트 트랙 `.aab` 빌드·자동 업로드(`com.mjcode.fridgemanager`, `REQUEST_INSTALL_PACKAGES` 제거, `PLAY_SERVICE_ACCOUNT_JSON`) 가이드 추가 | `android/app/build.gradle.kts`, `AndroidManifest.xml`, `scripts/smoke_test_release_apk.sh`, `.github/workflows/deploy-android-apk.yml`, `docs/04-guides/02-android-setup.md` |
| 2026-12-06 | 스모크 게이트 통과 시 `main` push에서도 `fridge-manager-latest.apk`·`latest.json` 자동 승격하도록 변경 (`workflow_dispatch` `upload_latest=false`로 프리뷰 전용 선택 가능) | `.github/workflows/deploy-android-apk.yml`, `docs/04-guides/02-android-setup.md` |
| 2026-12-06 | CI `ubuntu-latest` 에뮬레이터 KVM 권한 활성화(`/dev/kvm`), API 33 + RAM 2048MB 안정화 및 `.gitattributes` LF 고정 반영 | `.github/workflows/deploy-android-apk.yml`, `.gitattributes` |
| 2026-12-06 | Phase 17 — CI Release APK 에뮬레이터 스모크 게이트 추가, `latest.apk` 태그/수동 승격 분리, 인앱 원클릭 APK 다운로드·설치(`InAppApkUpdater`) 가이드 반영 | `docs/04-guides/02-android-setup.md` |
| 2026-11-21 | APK 보안 하드닝 지침 추가 — `network_security_config.xml` 기반 Release HTTPS 강제, 백업(`allowBackup`/`data_extraction_rules`) 토큰·DB 제외, 로그아웃 시 서버 토큰 폐기 및 Room·WorkManager 초기화, `Authorization` 로그 마스킹, `proguard-rules.pro` 및 `.gitignore` 규칙 명시 | `docs/04-guides/02-android-setup.md` |
| 2026-11-22 | Android APK 보안 하드닝 구현 — `network_security_config`(평문 HTTP 차단), `allowBackup=false`, 로그아웃 시 서버 호출·토큰·Room·WorkManager 일괄 정리, `Authorization` 로그 마스킹, ProGuard 규칙 | `AndroidManifest.xml`, `res/xml/network_security_config.xml`, `proguard-rules.pro`, `AppModule.kt`, `ApiService.kt`, `FridgeRepository.kt`, `MainViewModel.kt` |
| 2026-11-22 | Debug 빌드도 HTTPS 강제 — `src/debug` 네트워크 보안 예외(10.0.2.2/localhost/127.0.0.1 HTTP 허용) 제거 | `android/app/src/debug/res/xml/network_security_config.xml`(삭제) |
| 2026-11-22 | `API_BASE_URL`을 `https://myfridges.duckdns.org/api/v1/`로 확정 | `android/local.properties.example`, `docs/04-guides/02-android-setup.md` |
| 2026-11-25 | Kakao/Google 소셜 로그인 항목 제거 및 가족 전용 자체 인증(`로그인`/`가족 등록`) 안내로 현행화 | `docs/04-guides/02-android-setup.md` |
| 2026-11-25 | GitHub Actions Release APK 자동 서명(`signingConfigs`, `apksigner`) 및 네이버 MYBOX Open API 업로드(`scripts/upload_to_mybox.py`) 절차 추가 | `docs/04-guides/02-android-setup.md` |
| 2026-11-25 | 기본 APK 배포 대상을 토큰 만료 없는 기존 OCI 서버(`myfridges.duckdns.org`, `OCI_SSH_KEY` + Caddy `/releases/<APK_DOWNLOAD_PATH>/`)로 전환하고 네이버 MYBOX 업로드는 선택적 미러로 변경 | `docs/04-guides/02-android-setup.md` |
