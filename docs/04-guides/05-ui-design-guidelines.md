# 05. UI/UX 디자인 지침 및 Stitch MCP 워크플로우

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-14  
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

### Stitch MCP 연결 설정
- 저장소 루트 `.mcp.json`에 `stitch` 서버(HTTP, `https://stitch.googleapis.com/mcp`)가 프로젝트 범위로 등록되어 있습니다.
- API 키는 저장소에 커밋하지 않고 `X-Goog-Api-Key: ${STITCH_API_KEY}` 헤더로 환경 변수에서 읽습니다.
- 사용 전 준비: Stitch(<https://stitch.withgoogle.com>) 설정에서 API 키 발급 → `setx STITCH_API_KEY "<발급받은 키>"` → 터미널·Claude Code 재시작 → 프로젝트 MCP 서버 승인 → `claude mcp list`에서 `stitch` 연결 확인.

---

## 2. Stitch 프로젝트 및 확정 시안 목록

- **Stitch 프로젝트**: `우리집 냉장고 (Refrigerator Manager)` (`projects/14231993319818513329`)
- **공통 디자인 시스템**: `Minimal Modern White v2` (`assets/9c307ebc22af45ef88f956585df4f82a`, Phase 31에서 기존 `Fresh Kitchen Material`을 갱신 — 3절 참고)

| 화면 | 용도 | Stitch Screen ID | 상태 |
|---|---|---|---|
| **재고·장소 관리** | 메인 탭 1 — 요약 카드, 자유 트리 보관 장소 칩, D-Day 품목 카드, 남은 양 프로그레스 바, 빠른 수량 조절 | `projects/14231993319818513329/screens/d0e355f039074e90b1937fca6d757af1` | 시안 수정 완료 |
| **인증 및 가구 온보딩** | 가족 전용 자체 로그인(`로그인` / `가족 등록` 세그먼트 탭, 아이디·비밀번호, 등록코드), 새 우리집 만들기, 초대 코드 참여 | `projects/14231993319818513329/screens/5355023e5b484c05b05ecc476efc7f15` | 시안 수정 완료 |
| **새 품목 등록 (탭 페이지) (Phase 30)** | 하단 `등록` 탭 전체 페이지(흰 배경, 앱바 없음) — 제목 `새 품목 등록`·부제 `{가구이름}에 식재료를 추가해요`·`초기화`, 접힌 `AI로 자동 채우기 (선택)`, `사진으로 등록 (선택)`(카메라/앨범, 식재료 사진·영수증·바코드, WebP 자동 압축), `품목명 *`, `보관 장소 *` 트리 경로, `카테고리` 칩, `수량 · 유통기한` 묶음 행·`+ 유통기한이 다른 묶음 추가`·단위, `기한 관리`, 메모, 하단 고정 `등록하기`, 5개 탭(등록 선택) | `projects/14231993319818513329/screens/4c817debe86342beb284ef735a86bc47` | 확정 |
| **새 품목 등록 (바텀시트)** *(Phase 30에서 탭 페이지로 대체)* | 사진으로 등록(카메라/앨범, 식재료·영수증·바코드 인식 모드, 프리뷰), 품목명, 보관 장소 트리 경로 선택, 카테고리, 수량/단위, 기한 입력 | `projects/14231993319818513329/screens/3a9fe1d84db44a4cbb99cf1bc164f131` | 시안 수정 완료 |
| **식재료 상세정보 및 소비 기록 (통합 바텀시트)** | 품목 카드 클릭·`소비` 버튼 클릭 시 오픈 — 카테고리·D-Day 배지, 현재 보유 수량 스테퍼(`-`/`+`), 인라인 **먹고 남긴 양 기록**(빠른 비율 칩 `1/4`·`절반`·`3/4`·`전부`, `먹은 양`↔`남은 양` 연동 입력, 잔여량 미리보기 바, 한 줄 메모, `남은 양 기록`), 보관 장소 브레드크럼 및 `장소 이동`, 기한 정보·진행 바, 메모, `폐기`/`소비 완료` 액션 | `projects/14231993319818513329/screens/775d25d604ea45d38afd18459dc8bfab` | 통합 시안 확정 |
| **가족·알림 설정** | 메인 탭 2 — 구성원/초대 코드, WorkManager 로컬 알림 설정, 변경 이력 타임라인 | `projects/14231993319818513329/screens/a8c6c74d1dca43e58b31c77cc6ef8f05` | 시안 생성 완료 |
| **앱 시작 · 서버 연결 대기 (Launch Gate)** | 로그인과 별개로 앱 진입 시 서버 연결(`/api/v1/health`)을 확인하는 미니멀 런치 화면 — 브랜드 엠블럼, 모던 블루 스피너, 실시간 연결 상태 칩, 버전 표기 | `projects/14231993319818513329/screens/a67c73b93e654585a921a3d9c618c78b` | 구현 완료 |
| **앱 시작 · 서버 연결 실패 (Launch Gate Error)** | 서버 연결 실패 시 표시 — 원인 배지(DNS/타임아웃/오프라인/점검 등), 자동 기록된 진단 로그 요약 박스, `다시 연결하기` CTA, `오류 로그 자세히 보기` 액션 | `projects/14231993319818513329/screens/32b21460fa3448408b94295899b3c144` | 구현 완료 |
| **오늘 메뉴 (식재료 선택 · 냉장고 재료 전용 · 유튜브 영상)** | 메인 탭 3 — 조건 카드(선택 주재료 칩 프리뷰·`+ 식재료 선택`·`냉장고에 있는 재료로만 추천` 체크박스) 및 `냉장고 재료 전용` 추천 결과 카드(16:9 유튜브 레시피 영상 프리뷰·주재료 강조·기본 양념·장보기 불필요 확인) | `projects/14231993319818513329/screens/58c35bd0d4484e9c81917298eec0b1b3` | 구현 완료 |
| **오늘 메뉴 - AI 추천 실행 중 (스피너)** | `오늘 메뉴` 추천 실행 중 화면 — 상단 로딩 CTA, 전용 AI 진행 카드(모던 블루 스피너·실시간 `progress_stage` 배지·경과 시간·스켈레톤 플레이스홀더) | `projects/14231993319818513329/screens/8eb38e1cc3e14fd8946349edced96dd4` | 구현 완료 |
| **내 냉장고 식재료 복수 선택 (바텀시트)** | `오늘 메뉴` 식재료 선택 바텀시트 — 이름 검색, 동적 카테고리 필터 칩, 유통기한 D-Day 임박순 복수 체크리스트, 선택 수량 배지, `초기화` 및 `N개 식재료 적용하기` CTA | `projects/14231993319818513329/screens/6a1f02cd44cd4435aa47d19c069db325` | 구현 완료 |
| **식재료 상세정보 — 묶음별 소비 (Phase 36)** | 상세 시트 `묶음 N개` 섹션 — 합계·가장 빠른 D-day 헤더, FIFO 순 묶음 행(수량, `개봉` 칩, 기한·D-day), 선택한 묶음만 펼친 `이 묶음에서 먹은 양` 카드(1개 단위 프리셋, 개봉·수정·폐기), `+ 묶음 추가` | `projects/14231993319818513329/screens/3d0c40f1f2c947bea2df7bd3a3ab99f4` | 확정 |
| **등록 탭 묶음 행 · 개봉 다이얼로그 (Phase 36)** | 등록 탭 `수량 · 유통기한` 섹션의 묶음 행(수량 스테퍼+날짜, 삭제), `+ 유통기한이 다른 묶음 추가`, `합계 · 묶음 수` 요약 / `개봉하기` 다이얼로그(개봉 수량, 개봉 후 기한: 원래 기한·오늘부터 N일·날짜 선택) | `projects/14231993319818513329/screens/1c4da1b211fd4c6dbb30bc0db8686412` | 확정 |
| **다시 산 품목 합치기 (Phase 38)** | `냉장고에 넣기` 시트 행별 `기존 품목에 묶음으로 추가` 스위치(기본 켬, 보조 문구 `{장소} · {수량}{단위} ›`로 후보 변경, 켜면 장소 선택 숨김) / 등록 탭 이름 칸 아래 안내 카드(`이미 '{이름}'이 있어요`, 장소·수량, `사진·카테고리·장소는 기존 품목 그대로예요`, 토널 버튼 `기존 품목에 묶음 추가`). 색은 앱 `Theme.kt` v2 토큰을 따름 | `projects/14231993319818513329/screens/8d9fd19f6e634b3481e011ea4d0dcca8` | 확정 |
| **AI로 자동 채우기 — 펼친 상태 (Phase 28)** | 등록 탭의 `AI로 자동 채우기 (선택)` 카드 펼침 — 부제 `ChatGPT·Claude·Gemini에 사진을 보여 주고 받은 답을 붙여 넣으세요.`, `다음 품목: {이름} (남은 품목 N개)`·`건너뛰기`, ①② 안내, `프롬프트 복사`·`붙여넣기` 아웃라인 버튼, JSON 입력창, `내용 채우기`, Primary 색 완료 문구 | `projects/14231993319818513329/screens/23b9df3db49b4b90a2898e4226545fa1` | 확정 |
| **전체 탭 (Phase 8)** | 하단 `전체` 탭 — 프로필 카드(`프로필 및 냉장고 이름 수정`), 월간 소비 리포트, 메뉴 묶음 카드 3개(`보관 장소 설정`·`카테고리 관리` / `가족 초대 코드`·`유통기한 알림`·`최근 활동 이력` / `기능 제안 · 개발 메모`·`진단 · 오류 로그`), `로그아웃`. 시안에 있던 첫 묶음의 `동네 · 단골 마트` 행은 Phase 261에서 앱에서 제거(시안은 그대로) | `projects/14231993319818513329/screens/4b72cc33aa35453c98c58be0d4abd9ab` | 확정 |
| **카테고리 관리 (바텀시트) (Phase 8)** | `기본 카테고리`/`사용자 추가` 목록(위/아래 이동·수정·삭제), 삭제 시 `품목 이동 대상 카테고리` 선택·`이관 후 삭제`, 추가/수정 폼(이름·색상 선택·아이콘 선택) | `projects/14231993319818513329/screens/52d68935cadc4c4188e6037e9ff5a04b` | 확정 |
| **보관 장소 설정 (바텀시트) (Phase 8)** | 트리 목록(`하위 추가`·수정·삭제·위로/아래로), 수정 폼(이름·보관 유형·아이콘·상위 보관 장소), 삭제 방식 `다른 장소로 이동 후 삭제` / `하위 구역 및 품목 일괄 삭제`(경고) | `projects/14231993319818513329/screens/36bb9db678124b08af990c3cddffe9ba` | 확정 |
| **오늘 메뉴 — AI 엔진 선택 · 무료 AI 사용량 (Phase 24)** | 조건 카드 `AI 엔진 선택` 칩 4개(`자동 절약`·`GPT-5.6 대량 우선`·`Gemini 무료 우선`·`고품질 최소사용`)+설명, `무료 AI 잔여 사용량`·`자세히`, `무료 AI 사용량` 대시보드(버킷별 토큰·요청·웹검색 진행 바, 상태 칩 `사용 가능`/`잔여 적음`/`소진`/`미설정`, `가장 빠른 초기화`, `최근 실행 내역`) | `projects/14231993319818513329/screens/9c8d0518c4d049a4952e117edb8d0207` | 확정 |
| **오늘 메뉴 — 이번 추천 사용량 · 무료 AI 소진 안내 (Phase 24)** | `무료 AI 사용량이 모두 소진되었어요` 카드(`다음 이용 가능`, `오늘 추천 횟수는 차감되지 않았어요.`, 소진된 버킷, 다른 엔진으로 다시 추천, `무료 AI 사용량 자세히 보기`·`닫기`), 결과 카드의 `이번 추천 사용량`(토큰·검색 횟수, 펼친 단계별 내역) | `projects/14231993319818513329/screens/d7da8f4d55584384b587fbd69a2ef370` | 확정 |
| **오늘 메뉴 (단순화) (Phase 41)** | `오늘 메뉴` 탭 정리안 — 헤더(상태 칩·사용량 아이콘), 조건 카드(요약 한 줄 + `조건 변경` + `메뉴 추천받기`), `최근 추천` 시각 칩, 추천 메타 한 줄, 펼친 메뉴 카드 1개(영상 미리보기·`냉장고에 있는 재료` 칩·`기본 양념`·`부족한 재료` 한 행씩·예상 금액 한 줄·`부족 재료 N개 장보기에 추가`) + 접힌 메뉴 카드 2개(썸네일·제목·요약 줄). 명세: [05-ai-menu-recommendation.md](../03-features/05-ai-menu-recommendation.md) 4.1 | Screen ID 미확인 — 2026-12-14 생성 요청이 60초 응답 제한으로 끊겼고 화면 목록에 아직 나타나지 않음 | 생성 요청 · 사용자 확인 대기 |

### 2.1 Phase 8·24·28·30 시안과 앱 구현 대조 (2026-12-14)

네 Phase는 앱을 먼저 구현하고 시안을 나중에 만들었습니다. 생성 후 앱 코드와 대조해 **시안을 앱에 맞춘 항목**과 **차이로만 기록한 항목**을 나눕니다. 앱 코드는 바꾸지 않았습니다.

**시안을 앱에 맞춰 수정한 항목 (`edit_screens`)**
- 모든 탭 화면: Stitch가 넣은 상단 앱바(`우리집 냉장고`·알림 벨)를 지움. 앱 탭 화면은 앱바 없이 인라인 제목만 씀.
- Phase 28: 사진 섹션을 실제 구성(카메라/앨범 버튼, 모드 칩, `WebP 자동 압축`)으로 바꿈. 완료 문구를 앱 문구 `내용을 채웠습니다. 확인 후 등록해 주세요.`로 바꿈(`AddItemDraftState.kt`).
- Phase 24: `AI 엔진 선택`을 큰 라디오 카드 4개에서 앱과 같은 칩 4개+선택 설명 한 줄로 바꿈(선택 칩은 잉크 `#191F28` 채움). 상태 칩과 진행 바를 상태 색(사용 가능 초록·잔여 적음 주황·미설정 회색, 트랙 `#F2F4F6`)으로 바꿈(`quotaStatusColors`).
- Phase 30: 시간 초과로 결과를 확인할 수 없어 Phase 28 시안에서 파생해 빈 기본 상태로 만듦.

**차이로만 기록한 항목 (시안 그대로 둠)**
| 화면 | 시안 | 앱 구현 | 판단 |
|---|---|---|---|
| 전체 탭 | 메뉴 묶음 카드마다 작은 제목(`냉장고 및 장보기 관리`·`가족 및 알림`·`지원 및 진단`) | 제목 없는 카드 3개, 카드 좌우 여백 16dp(지침은 20dp) | 묶음 제목은 Phase 42(2026-12-14)에서 앱에 반영. 여백은 다른 탭도 16dp라 그대로 둠 |
| 카테고리·보관 장소 시트 | 목록·폼·삭제 확인을 한 화면에 쌓아 표시, 이동 대상은 드롭다운 | 추가/수정 폼과 삭제 확인은 `AlertDialog`, 이동 대상은 `FilterChip` 목록 | 시안은 상태를 한눈에 보이기 위한 합성 화면. 앱 방식 유지 |
| 카테고리 시트 | 색상 스와치 8개 중 일부가 회색 계열로 생성됨 | 앱 팔레트 색 사용 | 생성 결과의 한계. 앱 팔레트 기준 |
| 카테고리·보관 장소 시트 배경 | 시트 뒤에 `냉장고` 탭이 흐리게 보임 | `전체` 탭에서 열림 | 표시용 배경 차이일 뿐 |
| 소진 안내 카드 | `Gemini 무료 우선로 다시 추천` | 같은 문구(`${pref.label}로 다시 추천`) | 조사가 어색함 — 앱 문구 개선 후보(예: `Gemini 무료 우선으로 다시 추천`) |
| 이번 추천 사용량 결과 카드 | 16:9 썸네일 자리 이미지가 스크린샷에서 깨져 보임(수정 요청 후에도 동일) | 유튜브 썸네일 표시 | Stitch 렌더링 문제. 썸네일 배치는 기존 `오늘 메뉴` 시안(`58c35bd0…`) 기준 |

중간 생성본(`8f4d627c…`, `9ce0e3fa…`, `3728780d…`, `f9a9cc5e…`)은 위 수정 전 버전이라 기준으로 쓰지 않습니다. `e54c2b6f…`(`새 품목 등록 (전체 페이지)`)는 v1 틸 색 시안이라 쓰지 않습니다.

---

## 3. 디자인 시스템 지침 (Minimal Modern White v2)

> Phase 13(2026-12-01)에서 앱 UI를 **Minimal Modern White**(토스/당근 스타일)로 전면 개편했으나 본 절은 그 전의 `Fresh Kitchen Material`(틸 `#00685F`) 기준으로 남아 있었습니다. Phase 31(2026-12-09)에서 실제 코드(`android/.../ui/theme/Theme.kt`) 기준으로 다시 맞추고, 글자 대비를 WCAG AA(본문 4.5:1) 이상으로 높인 **v2** 값으로 확정했습니다. 코드 토큰 객체 이름(`FreshKitchenColors` 등)은 호환을 위해 유지합니다.

### 3.1 컬러 팔레트
| 역할 | 토큰 (`FreshKitchenColors`) | 색상 코드 | 사용처 |
|---|---|---|---|
| **Primary (Blue)** | `Primary` | `#1B64DA` | 주요 CTA 버튼, 활성 칩/탭, FAB, 강조 숫자 (흰 글씨 대비 5.4:1) |
| **Primary Pressed** | `PrimaryPressed` | `#174FB0` | 눌림·진한 강조 |
| **Primary Soft** | `PrimarySoft` | `#E8F3FF` | 소프트 블루 배지·선택 칩 배경 (위 Primary 글씨 대비 4.8:1) |
| **Primary Highlight** | `PrimaryHighlight` | `#C9E2FF` | 은은한 강조 하이라이트 |
| **Accent Surface / Border** | `AccentSurface` / `AccentBorder` | `#F5F9FF` / `#D6E6FF` | 보관 장소 선택 카드 등 옅은 강조 면 |
| **Ink Charcoal** | `PrimaryDark` | `#191F28` | 다크 필·강조 텍스트 |
| **Canvas Background** | `CanvasBackground` | `#F2F4F6` | 탭 화면 배경 (흰 카드가 떠 보이도록) |
| **Surface (Card)** | `SurfaceWhite` | `#FFFFFF` | 카드, 바텀시트, 폼 페이지(`등록` 탭) 배경 |
| **Surface Muted** | `SurfaceMuted` | `#F2F4F6` | 입력창·스테퍼·세그먼트 트랙. **캔버스와 같은 색이므로 반드시 흰 면 위에서만 사용** |
| **Border / Track** | `BorderSubtle` / `NeutralTrack` | `#E5E8EB` / `#D1D6DB` | 헤어라인 구분선 / 스위치 트랙·드래그 핸들 |
| **Text Primary / Secondary / Muted** | `TextPrimary` / `TextSecondary` / `TextMuted` | `#191F28` / `#4E5968` / `#5F6B78` | 본문 / 보조 본문 / 캡션·메타 (Muted 대비: 흰 배경 5.4:1, 캔버스 4.9:1) |

### 3.2 유통기한 D-Day 상태 배지 규칙
모든 리스트 및 상세 화면에서 D-Day 배지는 아래 시맨틱 컬러를 일관되게 사용합니다. 글자색은 모두 배경 대비 4.5:1 이상입니다.

| 상태 | 조건 | 배경색 | 텍스트색 | 대비 | 표기 예시 |
|---|---|---|---|---|---|
| **만료 (EXPIRED)** | `d_day < 0` | `#FFEEEE` | `#C9252F` | 4.9:1 | `D+2 만료` |
| **당일 (TODAY)** | `d_day == 0` | `#FFF3E0` | `#C2410C` | 4.7:1 | `D-Day` |
| **임박 (EXPIRING_SOON)** | `1 <= d_day <= alert_days` | `#FFF8E1` | `#B45309` | 4.7:1 | `D-2 소비기한` |
| **여유 (SAFE)** | `d_day > alert_days` | `#E8FAF0` | `#047857` | 5.1:1 | `D-14 소비기한` |
| **기한 없음 (NONE)** | `expiry_date == null` | `#F2F4F6` | `#5F6B78` | 4.9:1 | `기한 없음` |

### 3.3 레이아웃 및 컴포넌트 규칙
- **모서리 (`FreshKitchenShapes`)**: 카드 `Card` 20dp, 버튼·입력창 `Control` 14dp, 칩·배지 `Pill` 999dp, 바텀시트 상단 `Sheet` 28dp.
- **여백**: 화면 좌우 마진 20dp, 카드 내부 패딩 16dp.
- **타이포그래피**: 시스템 산세리프 + Material 3 스케일(`Theme.kt` `FreshTypography`), 숫자는 고정폭 숫자(`tnum`). 화면 제목은 `titleLarge`(21sp Bold)로 통일하고 새 코드에서 `fontSize`를 직접 지정하지 않습니다. 11sp(`labelSmall`)는 보조 메타 정보에만 씁니다.
- **하단 내비게이션 (Phase 30)**: 5개 탭 `냉장고`·`장보기`·`등록`(가운데)·`오늘 메뉴`·`전체`. 투명 인디케이터 + 0.5dp 헤어라인, 선택 탭은 `Icons.Rounded.*` + Bold, 비선택은 `Icons.Outlined.*`. `전체` 탭 아이콘은 `Menu`(Phase 31).
- **헤더**: 탭 화면은 별도 TopAppBar 없이 좌측 20dp 인라인 제목(`titleLarge`) + 우측 액션.
- **한 손 조작**: 품목 카드 `-`/`+` 스테퍼와 `이동`/`폐기`/`소비` 빠른 액션, 주요 생성 동작은 하단 탭·FAB·하단 고정 CTA.
- **브레드크럼**: 5단계 이상 깊은 보관 장소 경로는 `... > 냉동실 > 하단 서랍`처럼 축약.
- **아이콘 및 모션 규칙 (`android/DESIGN.md` 연동)**:
  - 이모지나 `✓` 같은 문자 기호 대신 `Icons.Outlined.*` 벡터 아이콘과 소프트 틴트 배지를 사용합니다.
  - 화면 전환 및 피드백은 `FreshKitchenMotion`(`140~200ms`, `FastOutSlowInEasing`) 기준으로 절제된 `Crossfade`, 방향성 `AnimatedContent`, `AnimatedVisibility`, `LazyColumn` `animateItem()`을 적용합니다.
- **다크 모드**: 현재 미지원(라이트 전용). 도입 시 별도 Phase로 진행합니다.

---

## 변경 이력
- **2027-01-01**: 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침. (문서)
- **2026-12-14**: **Phase 42 `전체` 탭 묶음 제목 앱 반영** — 2.1절 차이 표의 `전체 탭` 항목 갱신. (`docs/04-guides/05-ui-design-guidelines.md`, `android/app/src/main/java/com/fridge/manager/ui/screens/FamilyAndSettingsScreen.kt`)
- **2026-12-14**: **Phase 41 `오늘 메뉴 (단순화)` 시안 요청** — 조건 카드 축소, 메뉴 카드 접기, 부족 재료 한 행 표시 기준으로 Stitch 생성 요청(v2 디자인 시스템). 응답이 60초 제한으로 끊겨 Screen ID는 미확인. 배치 기준은 [05-ai-menu-recommendation.md](../03-features/05-ai-menu-recommendation.md) 4.1절. 앱 코드 변경 없음. (`docs/04-guides/05-ui-design-guidelines.md`)
- **2026-12-14**: **Phase 8·24·28·30 Stitch 시안 7종 확정** — 등록 탭(`4c817deb…`), AI로 자동 채우기 펼침(`23b9df3d…`), 전체 탭(`4b72cc33…`), 카테고리 관리 시트(`52d68935…`), 보관 장소 설정 시트(`36bb9db6…`), AI 엔진·사용량 대시보드(`9c8d0518…`), 이번 추천 사용량·소진 안내(`d7da8f4d…`)를 v2 디자인 시스템으로 생성하고 앱 코드와 대조. 2절 목록 등록, 대조 결과 2.1절 신설. 앱 코드 변경 없음.
- **2026-12-10**: **Phase 38 다시 산 품목 합치기 시안 확정** — `냉장고에 넣기` 합치기 스위치 행·등록 탭 같은 품목 안내 카드(`8d9fd19f6e634b3481e011ea4d0dcca8`)
- **2026-12-10**: **Phase 36 품목 묶음 시안 2종 확정** — 상세 시트 묶음 섹션(`3d0c40f1…`), 등록 탭 묶음 행·개봉 다이얼로그(`1c4da1b2…`) Stitch 생성 및 2절 목록 등록.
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
- **2026-12-09**: Stitch MCP 연결 설정 등록 — 저장소 루트 `.mcp.json`에 `stitch` HTTP 서버(`https://stitch.googleapis.com/mcp`, `X-Goog-Api-Key: ${STITCH_API_KEY}`)를 프로젝트 범위로 추가하고 `Stitch MCP 연결 설정` 절 신설. API 키는 환경 변수 `STITCH_API_KEY`로만 주입(커밋 금지).
- **2026-12-09**: Phase 30 — `새 품목 등록`을 바텀시트에서 하단 `등록` 탭 페이지로 전환하는 화면 항목 추가, 하단 내비게이션 규칙을 5개 탭 구성으로 갱신.
- **2026-12-09**: **Phase 31 디자인 기준 정비** — 3절을 실제 앱(Phase 13 Minimal Modern White) 기준으로 재작성하고 대비 개선 v2 색상(Primary `#1B64DA`, TextMuted `#5F6B78`, D-Day 배지 글자색 4종)·모서리(20/14/999/28dp)·여백 20dp·5개 탭·헤더 규칙 확정. Stitch 디자인 시스템도 같은 값으로 갱신.
