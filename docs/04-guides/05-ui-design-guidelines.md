# 05. UI/UX 디자인 지침 및 Stitch MCP 워크플로우

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-08  
> **관련 문서**: [프로젝트 개요](../01-planning/01-project-overview.md), [Android 개발 가이드](./02-android-setup.md), [보관 장소 및 재고 명세](../03-features/02-storage-and-inventory.md)

---

## 1. 기본 원칙: Stitch MCP 선(先) 디자인 → 후(後) 구현

본 프로젝트의 모든 UI/화면 개발은 **Google Stitch MCP를 통해 먼저 디자인 시안을 생성·확정한 뒤, 해당 시안을 기준으로 구현을 진행**하는 것을 원칙으로 합니다.

### 작업 절차
1. **요구사항 확인**: 구현할 기능 명세(`docs/03-features/`)와 화면 구성을 파악합니다.
2. **Stitch MCP 시안 생성/수정**:
   - 신규 화면이나 UI 개편 시 `stitch` MCP(`generate_screen_from_text`, `edit_screens` 등)를 사용해 프로젝트의 공통 디자인 시스템을 적용한 시안을 생성합니다.
   - 생성된 시안 스크린샷과 레이아웃을 검토하여 사용자 흐름 및 한국어 문구·배치를 확정합니다.
3. **확정 시안 기준 코드 구현**:
   - 확정된 Stitch 시안(스크린샷 및 HTML/디자인 토큰)을 단일 기준으로 삼아 `android/`(Jetpack Compose) 및 `web-proto/` UI를 구현합니다.
4. **문서 기록**: 시안 추가·변경 시 본 문서의 스크린 목록과 변경 이력을 업데이트합니다.

---

## 2. Stitch 프로젝트 및 확정 시안 목록

- **Stitch 프로젝트**: `우리집 냉장고 (Refrigerator Manager)` (`projects/14231993319818513329`)
- **공통 디자인 시스템**: `Fresh Kitchen Material` (`assets/9c307ebc22af45ef88f956585df4f82a`)

| 화면 | 용도 | Stitch Screen ID | 상태 |
|---|---|---|---|
| **재고·장소 관리** | 메인 탭 1 — 요약 카드, 자유 트리 보관 장소 칩, D-Day 품목 카드, 남은 양 프로그레스 바, 빠른 수량 조절 | `projects/14231993319818513329/screens/d0e355f039074e90b1937fca6d757af1` | 시안 수정 완료 |
| **인증 및 가구 온보딩** | 가족 전용 자체 로그인(`로그인` / `가족 등록` 세그먼트 탭, 아이디·비밀번호, 등록코드), 새 우리집 만들기, 초대 코드 참여 | `projects/14231993319818513329/screens/5355023e5b484c05b05ecc476efc7f15` | 시안 수정 완료 |
| **새 품목 등록 (바텀시트)** | 사진으로 등록(카메라/앨범, 식재료·영수증·바코드 인식 모드, 프리뷰), 품목명, 보관 장소 트리 경로 선택, 카테고리, 수량/단위, 기한 입력 | `projects/14231993319818513329/screens/3a9fe1d84db44a4cbb99cf1bc164f131` | 시안 수정 완료 |
| **식재료 상세정보 및 소비 기록 (통합 바텀시트)** | 품목 카드 클릭·`소비` 버튼 클릭 시 오픈 — 카테고리·D-Day 배지, 현재 보유 수량 스테퍼(`-`/`+`), 인라인 **먹고 남긴 양 기록**(빠른 비율 칩 `1/4`·`절반`·`3/4`·`전부`, `먹은 양`↔`남은 양` 연동 입력, 잔여량 미리보기 바, 한 줄 메모, `남은 양 기록`), 보관 장소 브레드크럼 및 `장소 이동`, 기한 정보·진행 바, 메모, `폐기`/`소비 완료` 액션 | `projects/14231993319818513329/screens/775d25d604ea45d38afd18459dc8bfab` | 통합 시안 확정 |
| **가족·알림 설정** | 메인 탭 2 — 구성원/초대 코드, WorkManager 로컬 알림 설정, 변경 이력 타임라인 | `projects/14231993319818513329/screens/a8c6c74d1dca43e58b31c77cc6ef8f05` | 시안 생성 완료 |
| **앱 시작 · 서버 연결 대기 (Launch Gate)** | 로그인과 별개로 앱 진입 시 서버 연결(`/api/v1/health`)을 확인하는 미니멀 런치 화면 — 브랜드 엠블럼, 모던 블루 스피너, 실시간 연결 상태 칩, 버전 표기 | `projects/14231993319818513329/screens/a67c73b93e654585a921a3d9c618c78b` | 구현 완료 |
| **앱 시작 · 서버 연결 실패 (Launch Gate Error)** | 서버 연결 실패 시 표시 — 원인 배지(DNS/타임아웃/오프라인/점검 등), 자동 기록된 진단 로그 요약 박스, `다시 연결하기` CTA, `오류 로그 자세히 보기` 액션 | `projects/14231993319818513329/screens/32b21460fa3448408b94295899b3c144` | 구현 완료 |
| **오늘 메뉴 (식재료 선택 · 냉장고 재료 전용 · 유튜브 영상)** | 메인 탭 3 — 조건 카드(선택 주재료 칩 프리뷰·`+ 식재료 선택`·`냉장고에 있는 재료로만 추천` 체크박스) 및 `냉장고 재료 전용` 추천 결과 카드(16:9 유튜브 레시피 영상 프리뷰·주재료 강조·기본 양념·장보기 불필요 확인) | `projects/14231993319818513329/screens/58c35bd0d4484e9c81917298eec0b1b3` | 구현 완료 |
| **오늘 메뉴 - AI 추천 실행 중 (스피너)** | `오늘 메뉴` 추천 실행 중 화면 — 상단 로딩 CTA, 전용 AI 진행 카드(모던 블루 스피너·실시간 `progress_stage` 배지·경과 시간·스켈레톤 플레이스홀더) | `projects/14231993319818513329/screens/8eb38e1cc3e14fd8946349edced96dd4` | 구현 완료 |
| **내 냉장고 식재료 복수 선택 (바텀시트)** | `오늘 메뉴` 식재료 선택 바텀시트 — 이름 검색, 동적 카테고리 필터 칩, 유통기한 D-Day 임박순 복수 체크리스트, 선택 수량 배지, `초기화` 및 `N개 식재료 적용하기` CTA | `projects/14231993319818513329/screens/6a1f02cd44cd4435aa47d19c069db325` | 구현 완료 |

---

## 3. 디자인 시스템 지침 (Fresh Kitchen Material)

### 3.1 컬러 팔레트
| 역할 | 색상 코드 | 사용처 |
|---|---|---|
| **Primary Deep (Teal)** | `#00685F` | 주요 CTA 버튼, 활성 탭/칩, FAB, 방장 배지, 프로필 아바타 |
| **Primary (Teal)** | `#0D9488` | 보조 강조, 토글/아이콘 액센트 |
| **Primary Soft / Mint** | `#CCFBF1` / `#9CF2E8` | 활성 바텀 네비 인디케이터, 추천/하위구역 배지 |
| **Canvas Background** | `#F8FAFC` | 앱 전체 배경 |
| **Surface (Card)** | `#FFFFFF` | 품목 카드, 설정 카드, 바텀시트 (소프트 섀도우 + `1px solid #E2E8F0`) |
| **Surface Muted (Soft Pill)** | `#EFF4F8` | 필(Pill) 입력창, 수량 스테퍼, 초대 코드 박스, 요약 카드 |
| **Text Primary / Muted** | `#0B1C30` / `#64748B` | 기본 본문 텍스트 / 보조 설명·경로 브레드크럼 |

### 3.2 유통기한 D-Day 상태 배지 규칙
모든 리스트 및 상세 화면에서 D-Day 배지는 아래 시맨틱 컬러를 일관되게 사용합니다.

| 상태 | 조건 | 배경색 | 텍스트색 | 표기 예시 |
|---|---|---|---|---|
| **만료 (EXPIRED)** | `d_day < 0` | `#FEE2E2` | `#DC2626` | `D+2 만료` |
| **당일 (TODAY)** | `d_day == 0` | `#FFEDD5` | `#EA580C` | `D-Day` |
| **임박 (EXPIRING_SOON)** | `1 <= d_day <= alert_days` | `#FEF3C7` | `#D97706` | `D-2 소비기한` |
| **여유 (SAFE)** | `d_day > alert_days` | `#DCFCE7` | `#16A34A` | `D-14 소비기한` |
| **기한 없음 (NONE)** | `expiry_date == null` | `#F1F5F9` | `#64748B` | `기한 없음` |

### 3.3 레이아웃 및 컴포넌트 규칙
- **Material Design 3 기반**: 카드 모서리 `16dp`, 버튼/입력창 `12dp`, 필터 칩 Pill(`9999px`), 화면 좌우 마진 `16dp`.
- **타이포그래피**: `Noto Sans` / `Pretendard` 계열 산세리프, 수량 및 D-Day 숫자는 고정폭 숫자(Tabular Figures) 사용.
- **한 손 조작(Thumb Zone) 최적화**:
  - 하단 네비게이션은 2개 핵심 탭(`재고·장소`, `가족·알림`) 유지.
  - 품목 카드 내 `-` / `+` 수량 스테퍼와 `이동` / `폐기` / `소비` 빠른 액션 버튼 배치.
  - 5단계 이상 깊은 보관 장소 경로는 브레드크럼 축약(`... > 냉동실 > 하단 서랍`) 처리.

- **아이콘 및 모션 규칙 (`android/DESIGN.md` 연동)**:
  - 이모지(`🥬`, `📁` 등)나 다중 버블 클립아트 대신 정제된 `Icons.Outlined.*` 벡터 아이콘과 소프트 틴트 스퀘어클 배지를 사용합니다. (하단 탭 활성 상태만 `Icons.Rounded.*`로 구분)
  - 화면 전환 및 피드백은 `FreshKitchenMotion`(`150~200ms`, `FastOutSlowInEasing`) 기준으로 절제된 `Crossfade`, 방향성 `AnimatedContent`, `AnimatedVisibility`, `LazyColumn` `animateItem()`을 적용합니다.

---

## 변경 이력
- **2026-11-21**: UI/UX 디자인 지침 및 Google Stitch MCP 선 디자인 → 후 구현 워크플로우 문서 최초 작성 (`Fresh Kitchen Material` 디자인 시스템 및 4개 핵심 화면 시안 ID 등록).
- **2026-11-21**: 확정된 Stitch 디자인 시스템 및 4종 시안을 Android Jetpack Compose UI에 반영 (`Theme.kt`, `AuthOnboardingScreen.kt`, `InventoryScreen.kt`, `FamilyAndSettingsScreen.kt`, `MainActivity.kt`), `testDebugUnitTest` 빌드·테스트 통과.
- **2026-11-21**: `InventoryScreen.kt` 상단 가구 스위처 드롭다운 및 품목 카드 `이동` 액션 다이얼로그 추가, `testDebugUnitTest` 재검증 통과.
- **2026-11-21**: Stitch 시안 4종과 1:1 시각 정합성 개선 — `#00685F` 딥 틸 & `#EFF4F8` 소프트 필 입력창 적용, `material-icons-extended` 벡터 아이콘 전환, 상단 앱바·D-Day 상단 컬러 바·카테고리/보관상태 드롭다운 필터·2열 보관장소 그리드 바텀시트·수직 타임라인 이력 구현.
- **2026-11-21**: Stitch MCP `새 품목 등록 (바텀시트)` 시안(`3a9fe1d84db44a4cbb99cf1bc164f131`) 개편 — 상단에 `사진으로 등록 (선택)` 섹션(카메라 촬영/앨범에서 선택 버튼, 식재료 사진·영수증·바코드 인식 모드 칩, 업로드 썸네일 프리뷰 및 AI 자동 채움 배지) 추가 및 기존 품목명 우측 소형 촬영 배지 정리.
- **2026-11-21**: Stitch MCP `식재료 상세정보 (모달 바텀시트)` 시안(`7590abd9569e4f668e419b85f69979f1`) 생성 및 등록 — 각 식재료 카드 클릭 시 상세정보(카테고리/D-Day 배지, 수량 스테퍼, 보관 장소 브레드크럼 및 이동, 기한 진행 바, 메모, 폐기/소비 완료 액션)를 확인할 수 있는 시안 확정.
- **2026-11-21**: Stitch MCP `소비·남은 양 기록 (모달 바텀시트)` 시안(`5a97fb41cec14ab58ceec70ce6ee0360`) 생성 및 등록 — 식재료 먹고 남긴 양을 빠른 비율 칩·직접 입력(먹은 양↔남은 양 연동)·메모로 기록하는 시안 확정.
- **2026-11-21**: Stitch MCP `식재료 상세정보 및 소비 기록 (통합 바텀시트)` 시안(`775d25d604ea45d38afd18459dc8bfab`) 생성 및 등록 — 기존 상세정보 바텀시트(`7590abd9569e4f668e419b85f69979f1`)와 소비·남은 양 기록 시트(`5a97fb41cec14ab58ceec70ce6ee0360`)를 하나의 통합 바텀시트로 합침.
- **2026-11-21**: 확정된 Stitch `식재료 상세정보 (모달 바텀시트)` 시안을 Android `InventoryScreen.kt`(`FoodItemDetailSheetContent`, `FreshItemCard` 클릭 핸들러)에 반영하고 `testDebugUnitTest` 빌드·테스트 통과 확인.
- **2026-11-21**: Stitch MCP `재고·장소 관리` 시안(`d0e355f039074e90b1937fca6d757af1`) 수정 — `식재료 상세정보 및 소비 기록 (통합 바텀시트)`의 먹고 남긴 양 기록과 연동되도록 각 품목 카드에 **남은 양 프로그레스 바**(`남은 양`, 잔여량/기준량·백분율 텍스트, 상태별 색상 바 `#00685F`·`#D97706`·`#DC2626`) 추가.
- **2026-11-21**: 수정된 `재고·장소 관리` 시안의 **남은 양 프로그레스 바**를 Android `InventoryScreen.kt`(`FreshItemCard`, `SharedPreferences` 기반 품목별 기준 수량 `baselineQuantities` 추적)에 구현하고 `testDebugUnitTest` 빌드·테스트 통과 확인.
- **2026-11-21**: 백엔드 `items.initial_quantity` 컬럼·Alembic 마이그레이션(`0002_add_item_initial_quantity`)·API 응답(`ItemResponse`) 및 Android `ItemDto`/`ItemEntity`/`FoodItem` 데이터 계층을 연동하여 기기 간 남은 양 프로그레스 바 기준 수량 동기화 완료 (`pytest` 9건 및 Android `testDebugUnitTest` 통과).
- **2026-11-21**: 확정된 Stitch `새 품목 등록 (바텀시트)` 사진 등록 시안(`3a9fe1d84db44a4cbb99cf1bc164f131`)을 Android `InventoryScreen.kt`(사진 등록 섹션·카메라/앨범 피커·인식 모드 칩·2단계 WebP 프리뷰, 목록 썸네일, 상세 고해상도 이미지) 및 백엔드 미디어 API에 구현하고 `pytest`·`testDebugUnitTest` 통과 확인.
- **2026-11-25**: Stitch MCP `인증 및 가구 온보딩` 시안(`5355023e5b484c05b05ecc476efc7f15`) 개편 — 카카오/Google 소셜 로그인 버튼을 제거하고, `로그인` / `가족 등록` 2단 세그먼트 탭, 아이디·비밀번호(표시/숨김 토글) 소프트 필 입력창, `#00685F` 로그인 버튼 및 `"우리집 가족 전용 · 2인 등록 완료 시 외부 가입 자동 차단"` 보안 배지 반영.
- **2026-11-25**: **Phase 5.3 Android UI 현대화 (`ui-skills` 적용) 완료** — `android/DESIGN.md` 및 `design-plans/01~04` 수립 후 `Theme.kt`(`FreshTypography` M3 스케일 복원·`FreshKitchenShapes`·`FreshKitchenMotion`), `MainActivity.kt`(Crossfade·방향성 탭 전환·Outlined/Rounded 활성 아이콘), `AuthOnboardingScreen.kt`(미니멀 브랜드 엠블럼·플랫 16dp 카드·세그먼트 전환), `InventoryScreen.kt`(통합 상단바·빈 상태 CTA·삭제/폐기 확인 다이얼로그·`animateItem()`·이모지 전면 벡터화), `FamilyAndSettingsScreen.kt`(로그아웃 확인 다이얼로그·알림 `AnimatedVisibility`·플랫 16dp 카드) 반영 및 Gradle 8.9 `testDebugUnitTest`·`assembleDebug` 통과.
- **2026-11-25**: **Android 어댑티브 앱 아이콘 및 알림 아이콘 적용** — `#00685F` 딥 틸 배경 + 미니멀 냉장고 벡터(`ic_launcher_foreground.xml`), Android 13+ 테마 아이콘용 모노크롬 레이어(`ic_launcher_monochrome.xml`), `mipmap-anydpi-v26/ic_launcher(.xml/_round.xml)`, `AndroidManifest.xml` 등록 및 `NotificationHelper.kt` 전용 알림 아이콘(`ic_notification_fridge.xml`) 적용.
- **2026-12-06**: Stitch MCP **앱 시작 · 서버 연결 게이트(Launch Gate)** 시안 2종 생성 및 등록 — 연결 대기 스피너 화면(`a67c73b93e654585a921a3d9c618c78b`) 및 연결 실패·진단 로그 요약 화면(`32b21460fa3448408b94295899b3c144`), Minimal Modern White(`#FFFFFF`/`#F2F4F6`, `#3182F6`, `#191F28`) 톤 적용.
- **2026-12-06**: 확정된 **앱 시작 · 서버 연결 게이트(Launch Gate)** 시안 2종을 Android `LaunchConnectionGateScreen.kt` 및 `MainActivity.kt` 최상단 진입 흐름에 반영 완료 (`testDebugUnitTest`·`assembleDebug` 통과).
- **2026-12-08**: Stitch MCP **오늘 메뉴**(`58c35bd0d4484e9c81917298eec0b1b3`, 16:9 유튜브 레시피 영상 프리뷰 카드 반영 수정), **오늘 메뉴 - AI 추천 실행 중 (스피너)**(`8eb38e1cc3e14fd8946349edced96dd4`) 및 **내 냉장고 식재료 복수 선택 (바텀시트)**(`6a1f02cd44cd4435aa47d19c069db325`) 시안 3종 생성·등록 (Minimal Modern White 톤 적용).
- **2026-12-08**: 확정된 Phase 23 시안 3종을 Android에 구현 완료 — `TodayMenuScreen.kt`(조건 카드 선택 주재료 칩·`냉장고에 있는 재료로만 추천` 체크박스, `냉장고 재료 전용 · 장보기 불필요` 결과 카드, `NO_FRIDGE_ONLY_MENU_FOUND` 폴백 가이드) 및 `TodayMenuPhase23Components.kt`(`IngredientPickerBottomSheet`, `MenuGeneratingProgressCard`, 16:9 유튜브 썸네일 프리뷰 카드, `YoutubePlayerDialog` 인앱 플레이어), `AI_MENU_TEMPORARILY_DISABLED=false` 재활성화 (`testDebugUnitTest`·`assembleDebug` 통과).
