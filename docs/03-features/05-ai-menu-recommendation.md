# 05. AI 오늘의 메뉴 추천 & 주변 마트·편의점·인터넷 쇼핑 가격 비교

> **상태**: 확정 (Final)  
> **최종 수정일**: 2026-12-08  
> **관련 문서**: [DB ERD](../02-architecture/03-database-erd.md), [REST API 명세](../02-architecture/04-api-spec.md), [장보기 리스트 명세](./04-shopping-list.md), [OCI Always Free 인프라 설계](../02-architecture/02-oci-always-free-infra.md)

---

## 1. 목적 및 핵심 사용자 시나리오

가정의 냉장고 속 보유 식재료(유통기한 임박 품목 또는 사용자가 직접 선택한 주재료)를 최대한 활용해 **오늘의 메뉴**를 추천하고,
1. 실제 조리에 참고할 수 있는 **검증된 한국어 레시피 링크**를 제공하며,
2. 레시피 재료 중 **내 냉장고에 있는 재료**는 보유 수량과 유통기한(`D-Day`)을 함께 매칭해 보여주고,
3. **냉장고에 없는 부족한 재료**는 **내 주변 오프라인 마트**, **주변 편의점(실시간 재고/가격)**, **인터넷 쇼핑(쿠팡·네이버쇼핑·컬리·이마트몰 등)** 가격 및 링크를 동시에 비교해 제공하며,
4. 부족한 재료를 버튼 한 번으로 기존 **가구 공유 장보기 리스트(Phase 6)**에 바로 추가하는 기능입니다.
5. 사용자가 **특정 식재료 여러 개를 직접 지정(`selected_item_ids`)**하거나 **추가 장보기 없이 냉장고 재료(+ 기본 양념류)만으로 요리 가능한 메뉴만 추천(`fridge_only`)**받을 수 있습니다.

---

## 2. AI 에이전트 아키텍처 (`LangGraph` + `DeepAgents` 하이브리드)

### 2.1 역할 분담
- **`LangGraph` (`StateGraph`) — 확정적 파이프라인 제어**:
  1. `load_inventory`: DB에서 가구 `ACTIVE` 재고를 조회해 유통기한 임박순으로 정리하고, `selected_item_ids` 지정 시 선택 주재료(`selected_inventory`)와 보조 재고(`other_inventory`)를 분리 구성.
  2. `deep_research`: `DeepAgents` 컴파일 그래프 실행 (`OPENAI_MODEL=gpt-6-luna`, 고속 구조화 모드 `AI_MENU_PIPELINE=fast` 지원). `fridge_only=true` 시 가격 비교 단계를 생략.
  3. `verify_and_match`: 보유 재료의 실제 DB `item_id`·수량 재매칭(`used_selected_items` 포함), 외부 URL(`http://`, `https://`만 허용) 정제, 유튜브 URL/영상 ID(`youtube_url`, `youtube_video_id`, `youtube_title`) 허용 목록·oEmbed 실존 검증, 예상 비용 보정 및 `fridge_only` 제약(`missing_ingredients` 차단, 기본 양념 화이트리스트 검증) 적용.
  4. `persist_result`: 최종 결과를 `menu_recommendations` 테이블에 저장.
- **`DeepAgents` (`create_deep_agent`) — 자율 리서치 및 서브에이전트 위임**:
  - **Supervisor Agent**: 냉장고 재고와 사용자 조건(인원수, 조리시간, 스타일, 제외 재료, 선택 주재료, 냉장고 재료 전용 여부, 위치)을 분석해 서브에이전트에 작업 위임.
  - **`recipe_researcher`**: OpenAI Responses API 내장 `web_search`로 실제 접속 가능한 한국어 레시피와 참고 링크(및 가능한 경우 한국어 유튜브 레시피 영상 URL) 탐색.
  - **`price_researcher`** (`fridge_only=false`일 때만 활성, `fridge_only=true` 시 생략): 부족 재료별 3단 가격 조회:
    - **보조 툴 (`daiso-mcp`, `https://mcp.aka.page`)**: `httpx` 경량 원격 호출(5초 타임아웃)로 **네이버 지역 검색(주변 마트 위치)** 및 **편의점(GS25·CU·세븐일레븐·이마트24) 실시간 가격·재고** 조회. 장애/지연 시 예외 없이 자동 폴백.
    - **`OpenAI web_search`**: 주변 대형마트/동네 마트 신선식품 시세 + 인터넷 쇼핑(쿠팡·네이버쇼핑·컬리·이마트몰) 최저가·배송비·구매 링크 조회.

### 2.2 OCI 1GB RAM 경량화 & 보안 원칙
- **지연 임포트(Lazy Import)**: `langgraph`/`deepagents`/`langchain-openai`는 첫 추천 요청 시점에 로드.
- **가상 파일시스템 격리**: `deepagents`는 인메모리 `StateBackend`만 사용하며 호스트 디스크/셸 실행(`execute`)을 차단.
- **비용·루프 제어**: `ai_menu_recursion_limit=15`, `ai_menu_timeout_seconds=75`, `POST /menu-recommendations` 분당 5회 Rate Limit 및 **가구당 일일 1회 요청 제한** 적용.
- **테스트 모드 & 다계층 검증**: `AI_MENU_MODE=stub`은 API 통합 테스트와 키 미설정 로컬 개발용으로 유지하며, 실제 `LangGraph` + `DeepAgents` 파이프라인의 동작·조립·툴 호출·Live 스모크 검증은 [테스팅 전략 가이드(섹션 2.4)](../04-guides/03-testing-strategy.md#24-ai-파이프라인-langgraph--deepagents-다계층-테스트-구조)의 4계층(Tier 1 ~ Tier 4) 구조를 따릅니다.

### 2.3 일일 요청 제한 및 가족 구성원 결과 공유 정책 (Phase 14)
- **가구당 하루 1회 제한 (DB 기반, KST 자정 초기화)**:
  - 환경변수 `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD` (기본값 `1`)로 가구별 일일 AI 요청 한도를 제어합니다.
  - 기준 일자는 **한국 표준시(KST, `Asia/Seoul`, UTC+9) 당일 `00:00:00` ~ 익일 `00:00:00`**이며, 서버가 재시작되어도 DB(`menu_recommendations`) 기록을 기준으로 제한이 유지됩니다.
  - `status`가 **`RUNNING` 또는 `SUCCEEDED`**인 레코드만 일일 사용 횟수로 집계합니다. (`FAILED`는 횟수를 차감하지 않아 장애 시 재시도 가능하며, `RUNNING` 중복 동시 요청도 차단합니다.)
  - 한도 도달 시 `POST /menu-recommendations`는 **`429 AI_DAILY_LIMIT_REACHED`**를 반환하며, `details`에 `daily_limit`, `used_today`, `remaining_today`, `resets_at`, `today_recommendation_id`를 포함합니다.
- **가족 구성원(2인) 결과 공유**:
  - 추천 결과는 가구(`household_id`) 단위로 저장·조회되므로, 한 명의 구성원이 오늘의 메뉴를 추천받으면 다른 구성원도 **`오늘 메뉴` 탭에서 동일한 추천 결과를 즉시 함께 조회**할 수 있습니다.
  - `MenuRecommendationResponse`에 요청자 닉네임(`requested_by_nickname`)을 포함하고, `GET /menu-recommendations/status`에 오늘 사용 횟수(`used_today`), 잔여 횟수(`remaining_today`), 다음 초기화 시각(`resets_at`), 오늘 생성된 추천 ID(`today_recommendation_id`)를 제공합니다.
- **입력 토큰 경량화**:
  - 냉장고 재고가 많을 경우 유통기한 임박순 상위 N개(기본 30개, `AI_MENU_MAX_INVENTORY_ITEMS`)만 프롬프트에 전달하고 빈 `memo` 필드를 제외해 1회 호출 토큰 소모를 줄입니다.

### 2.4 내 냉장고 식재료 직접 선택 및 냉장고 재료 전용 추천 정책 (Phase 23)

#### 1) 내 냉장고 식재료 직접 선택 (`selected_item_ids`)
- **선택 동작**: 요청 본문의 `selected_item_ids`(중복 제거, 양의 정수, 최대 30개)에 현재 가구의 `ACTIVE` 식재료 ID를 원하는 만큼 지정합니다.
  - **빈 목록(`[]`, 기본값)**: 기존과 동일하게 가구 내 전체 `ACTIVE` 재고를 유통기한 임박순으로 정렬해 추천합니다.
  - **1개 이상 선택 시**: 선택된 식재료를 프롬프트의 **최우선 주재료(`selected_inventory`)**로 지정해 메뉴 구성의 핵심 재료로 활용하고, 나머지 보유 `ACTIVE` 식재료(`other_inventory`)는 곁들임·부재료 후보로 함께 전달합니다.
  - **슬라이싱 우선 포함 보장**: `AI_MENU_MAX_INVENTORY_ITEMS`(기본 30개) 토큰 슬라이싱 시 선택된 식재료는 잘리지 않고 100% 우선 포함되며, 남은 슬롯에만 비선택 재고(임박순)를 채웁니다.
- **보안 및 일일 한도 보호(Pre-Reservation Validation)**:
  - 일일 한도(`RUNNING` 레코드) 선점 **전에** 요청된 `selected_item_ids`가 모두 해당 가구(`household_id`) 소속이며 `status == "ACTIVE"`인지 일괄 검증합니다.
  - 타 가구의 `item_id`나 이미 소비·폐기·삭제된 ID가 1개라도 포함되면 타 가구 ID 존재 여부를 추측할 수 없도록 구분 없이 **`400 INVALID_SELECTED_ITEMS`**를 반환합니다(일일 횟수 미차감).
- **결과 매칭**: `verify_and_match_output`에서 각 메뉴가 실제로 활용한 선택 식재료명 목록(`used_selected_items`)을 확정적으로 산출하고, 선택 식재료를 더 많이 포함한 메뉴 순으로 우선 배치합니다.

#### 2) 냉장고에 있는 재료로만 추천 (`fridge_only`, 기본값 `false`)
- **기본 양념 예외 화이트리스트 (`BASIC_PANTRY_STAPLES`)**:
  - 추가 장보기 없이 조리 가능 여부를 판정할 때, 가정 내 상비 기본 양념류 **12종**(`물`, `소금`, `설탕`, `간장`, `식용유`, `후추`, `참기름`, `고춧가루`, `고추장`, `된장`, `식초`, `마늘(다진마늘)`)만 냉장고 DB 재고가 없어도 예외로 허용합니다.
  - 주재료(고기·생선·채소·계란·두부·면·밥·유제품 등)나 특수 소스·재료(굴소스·치즈·버터·생크림 등)는 **DB `ACTIVE` 재고에 없는 한 절대 사용할 수 없습니다.**
- **프롬프트 & 검증 제약**:
  - `fridge_only=true` 시 AI 출력의 `missing_ingredients`는 반드시 빈 배열(`[]`)이어야 하며, `estimated_missing_cost_nearby_krw = None`, `estimated_missing_cost_online_krw = None`으로 강제합니다.
  - 조리에 필요한 기본 양념류는 메뉴별 `pantry_seasonings` 필드에 표시합니다.
  - `verify_and_match_output`은 `fridge_only=true`일 때 `available_ingredients`의 모든 항목이 실제 DB 재고(`matched_item_id != None`) 또는 `BASIC_PANTRY_STAPLES`에 해당하는지 검증하고, 미매칭 주재료나 `missing_ingredients`가 남아 있으면 해당 메뉴를 제외하거나 보정합니다.
- **불필요한 가격 비교 단계 생략 (속도·토큰 최적화)**:
  - `DeepAgents` 모드: `build_menu_supervisor(..., enable_price_research=False)`로 `price_researcher` 서브에이전트와 `daiso_tools`를 그래프에서 제외해 `recipe_researcher` + `web_search`만 실행합니다.
  - `Fast` 구조화 파이프라인(`AI_MENU_PIPELINE=fast`): `DaisoMcpClient().search_nearby_marts()` 프리패치를 건너뛰고, 시스템·사용자 프롬프트에서 주변 마트·편의점·인터넷 쇼핑 가격 조사 지시를 제거합니다.
  - `Stub` 모드(`AI_MENU_MODE=stub`): `missing_ingredients=[]`, `fridge_only=True`, `pantry_seasonings`, 선택 재료 반영 `used_selected_items`를 반환합니다.
- **빈 냉장고 사전 차단**: `fridge_only=true` 요청 시 가구에 `ACTIVE` 식재료가 0건이면 일일 한도를 선점하지 않고 즉시 **`400 EMPTY_FRIDGE_INVENTORY`**를 반환합니다.

#### 3) 메뉴 조합 불가 시 2단계 안내 및 폴백 정책
1. **1차 폴백 (초간단 메뉴 제안 + 안내 배너)**:
   - 사용자가 선택한 일부 식재료(`selected_item_ids`)만으로 완전한 요리가 어렵더라도, 가구 내 **다른 보유 `ACTIVE` 식재료(`other_inventory`) + 기본 양념류**를 조합해 만들 수 있는 현실적인 초간단 가정식(볶음·구이·비빔·덮밥·국 등) 1~2가지를 우선 제안하고, 응답 상단 `fallback_notice`에 `"선택한 재료만으로 메뉴 구성이 제한되어 냉장고 내 다른 보유 재료를 함께 활용했어요."`와 같은 안내 문구를 제공합니다.
2. **2차 폴백 (조합 완전 불가 시 일일 한도 미차감 및 전환 가이드)**:
   - 보유 재고가 지나치게 적어(예: 단일 음료·양념 1개만 보유 등) `verify_and_match_output` 통과 후 `BASIC_PANTRY_STAPLES` 외 부족 재료 없이 추천 가능한 메뉴가 **0건**인 경우:
     - 해당 작업은 `FAILED` / `error_code = "NO_FRIDGE_ONLY_MENU_FOUND"`로 기록합니다(동기 요청 시 HTTP `422 Unprocessable Entity`, 비동기 요청 시 폴링 결과 `status="FAILED"`).
     - `FAILED` 상태는 `AI_MENU_DAILY_LIMIT_PER_HOUSEHOLD` 집계 대상(`RUNNING`/`SUCCEEDED`)에서 제외되므로 **일일 1회 추천 횟수가 차감되지 않습니다.**
     - Android 앱은 전용 안내 카드("선택한 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요")와 함께 **`식재료 다시 선택`**, **`장보기 포함 추천으로 전환`** 1탭 액션을 제공합니다.

#### 4) 유튜브 레시피 영상 연동 및 검증 정책 (Phase 23)
- **확장 필드 (`RecommendedMenu`)**: 기존 `recipe_url`/`recipe_source` 외에 선택 필드 **`youtube_url`**, **`youtube_video_id`**(`^[A-Za-z0-9_-]{11}$`), **`youtube_title`**을 제공합니다(영상이 없으면 모두 `null`).
- **보안 허용 목록 & ID 추출**:
  - 유튜브 호스트 허용 목록(`youtube.com`, `www.youtube.com`, `m.youtube.com`, `youtu.be`)에 일치하는 URL만 수용하고, `watch?v=`, `youtu.be/`, `shorts/`, `embed/` 형식에서 11자리 영상 ID를 결정론적으로 추출합니다.
  - `recipe_url` 자체가 유튜브 링크인 경우 자동으로 `youtube_url`/`youtube_video_id`로 승격합니다.
- **환각·깨진 영상 차단 (oEmbed 경량 검증)**:
  - `verify_and_match_output` 단계에서 API 키가 필요 없는 공개 YouTube oEmbed 엔드포인트(`https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v={id}&format=json`, 3초 타임아웃)로 영상 실존 여부를 확인하고 `youtube_title`을 보강합니다. 존재하지 않거나 비공개/오류 영상 ID는 즉시 `null`로 제거해 깨진 플레이어 노출을 방지합니다(네트워크 일시 장애 시에는 보수적으로 URL 허용 또는 안전 폴백).
- **탐색 전략 (`DeepAgents` / `Fast` / `Stub`)**:
  - `DeepAgents`: `recipe_researcher`가 `web_search`로 실제 존재하는 한국어 유튜브 요리 영상을 함께 조사합니다.
  - `Fast` 구조화 파이프라인: 선택적 환경변수 `YOUTUBE_API_KEY`가 설정된 경우 YouTube Data API v3(3초 타임아웃, 미설정 시 자동 생략) + oEmbed 검증으로 실존 영상을 보강합니다.
  - `Stub`: UI 및 인앱 재생 테스트를 위해 검증된 샘플 유튜브 영상 정보를 반환합니다.

---

## 3. 데이터 모델 & 장보기 리스트 연동

- **`households` 확장**: `region_name`(예: `서울 강남구 역삼동`), `preferred_marts`(예: `이마트,홈플러스,쿠팡`) 저장.
- **`menu_recommendations`**: 가구별 추천 요청 컨텍스트(`request_context_json`)와 추천 결과(`result_json`), 사용 모델명(`model_name`)을 DB 벤더 중립 `Text`로 저장. 기존 `(household_id, created_at)` 인덱스를 활용해 별도 테이블/마이그레이션 없이 일일 사용량을 집계하며, Phase 23의 `selected_item_ids`, `fridge_only`, `selected_item_names`, `used_selected_items`, `pantry_seasonings`, `fallback_notice` 및 메뉴별 `youtube_url`, `youtube_video_id`, `youtube_title` 역시 기존 JSON 컬럼에 하위 호환으로 저장됩니다.
- **장보기 리스트 원클릭 추가 (`POST .../add-to-shopping`)**: 선택한 부족 재료를 `shopping_items`에 일괄 등록하며, 예상 가격·구매처 정보를 `memo`에 자동 기록합니다.

---

## 4. UI/UX 규칙 (Minimal Modern White)

- 하단 `NavigationBar`에 3번째 탭 **`오늘 메뉴`** (`Icons.Outlined.RestaurantMenu`) 배치.
- GPS(`ACCESS_COARSE_LOCATION`) 권한이 허용되면 현재 좌표를 전달하고, 거부/미설정 시 가구에 저장된 `region_name`으로 자동 폴백.
- **일일 1회 제한 및 공유 표시**:
  - 상단 상태 배지 또는 조건 카드에 오늘 잔여 횟수(`오늘 1/1회 남음` 또는 `오늘 추천 완료 · 내일 0시 초기화`)를 표시합니다.
  - 이미 오늘 가구에서 추천을 완료한 경우 **새 추천 생성 버튼을 비활성화**하고, 누가 언제 받은 추천인지(`예: OO님이 받은 오늘의 추천`)와 함께 두 구성원 모두 동일한 메뉴 카드를 바로 공유해 볼 수 있도록 표시합니다.
- **임시 비활성화 모드 (`Phase 14.1`)**:
  - 운영 정책상 AI 추천 기능을 일시 중단할 필요가 있을 때, `TodayMenuScreen.kt`의 `AI_MENU_TEMPORARILY_DISABLED` 플래그로 추천 생성 버튼(`지금 냉장고로 메뉴 추천받기`), `조건 변경` 버튼, 식재료 선택 액션, 오류 배너 재시도 버튼을 일괄 비활성화하고 상태 배지를 `일시 중단`으로 표시합니다. 기존에 저장된 추천 히스토리 열람은 유지됩니다.
- **식재료 직접 선택 & 냉장고 재료 전용 추천 UI (`Phase 23`)**:
  - 조건 카드 내에 **선택한 주재료 칩 프리뷰**(`+ 식재료 선택` 버튼, 개별 칩 `×` 해제, 미선택 시 `"전체 재료 · 임박순 자동 선택"` 표시)와 **`냉장고에 있는 재료로만 추천` 체크박스**(기본 해제, 부제: `"추가 장보기 없이 보유 재료와 기본 양념만 사용해요"`)를 배치합니다.
  - `+ 식재료 선택` 클릭 시 **`IngredientPickerBottomSheet`**를 열어 이름 검색, 가구 동적 카테고리 필터 칩, 유통기한 D-Day 임박순 정렬 복수 체크리스트, 선택 개수 배지, `초기화`, `N개 식재료 적용하기` CTA를 제공합니다.
  - `fridge_only=true` 추천 결과 카드 상단에는 **`냉장고 재료 전용 · 장보기 불필요`** 배지를 표시하고, 선택 주재료 강조 칩, `기본 양념: ...` 안내 줄(`pantry_seasonings`), `fallback_notice` 안내 배너(있을 경우) 및 `"추가 장보기 없이 지금 바로 만들 수 있어요"` 확인 스트립을 표시합니다.
  - `NO_FRIDGE_ONLY_MENU_FOUND` 실패 시에는 일일 횟수가 차감되지 않았음을 안내하고 **`식재료 다시 선택`** / **`장보기 포함 추천으로 전환`** 버튼을 제공합니다.
- **추천 실행 중 스피너 & 완료 시 자동 콘텐츠 반영 (`Phase 23`)**:
  - `isGenerating == true` 상태에서는 조건 카드 하단에 전용 **`MenuGeneratingProgressCard`**(애니메이션 `CircularProgressIndicator`, `"AI가 오늘의 메뉴를 추천하고 있어요"`, 실시간 `progress_stage`, 경과 시간 `N초 경과`, 스켈레톤 플레이스홀더)를 표시해 실행 중 상태를 명확히 알립니다.
  - 추천이 `SUCCEEDED`로 완료되면 `TodayMenuScreen`의 `selectedRecommendationId`를 방금 완료된 신규 추천 ID로 자동 전환하고 `AnimatedContent`로 새 메뉴 카드 및 레시피·영상 콘텐츠를 즉시 채워 표시합니다.
- **유튜브 레시피 영상 바로 보기 (`Phase 23`)**:
  - `youtube_video_id`가 존재하면 메뉴 카드 내부에 **16:9 유튜브 썸네일 프리뷰 카드**(`https://img.youtube.com/vi/{videoId}/hqdefault.jpg` + 레드 재생 버튼 오버레이 + 영상 제목 + `"바로 재생"` 배지)를 표시합니다.
  - 프리뷰 카드를 탭하면 도메인 허용 목록(`youtube-nocookie.com`, `youtube.com`, `googlevideo.com`, `ytimg.com` 등)이 적용된 **인앱 유튜브 플레이어 다이얼로그**(`WebView` `https://www.youtube-nocookie.com/embed/{videoId}?autoplay=1&rel=0&playsinline=1`)로 바로 재생하며, 임베드 제한 영상 대비 상단 **`유튜브 앱으로 열기`** 폴백 버튼을 함께 제공합니다.
  - `youtube_video_id` 없이 검증된 `youtube_url`만 있는 경우 컴팩트한 `"유튜브 영상 보기 ↗"` 외부 링크 버튼을 제공하고, 둘 다 `null`이면 영상 영역을 숨깁니다.
- 메뉴 카드 내부에 **참고 레시피 보기 링크**, **냉장고 보유 재료 칩(수량·D-Day)**, **부족 재료별 주변 마트/편의점 vs 인터넷 쇼핑 가격 비교 카드**(`fridge_only=false`이면서 부족 재료가 있을 때만 표시), **장보기 리스트에 추가 CTA** 배치.

---

## 5. 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-11-30 | AI 오늘의 메뉴 추천(`LangGraph` + `DeepAgents` 하이브리드, `gpt-6-luna`, `daiso-mcp` 경량 보조 툴, 주변 마트·편의점·인터넷 쇼핑 가격 비교 및 장보기 연동) 기능 명세 최초 작성 | `docs/03-features/05-ai-menu-recommendation.md` |
| 2026-11-30 | `LangGraph` + `DeepAgents` 4계층 테스트 전략 링크 반영 (`Phase 7.1`) | `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md` |
| 2026-12-01 | 토큰 절감을 위한 **가구당 하루 1회(KST 자정 초기화) DB 기반 요청 제한**, 가족 구성원 결과 공유 표시 및 입력 재고 토큰 경량화 정책 추가 (`Phase 14`) | `docs/03-features/05-ai-menu-recommendation.md` |
| 2026-12-05 | 운영 정책에 따른 **AI 메뉴 추천 버튼 임시 비활성화** 모드(`AI_MENU_TEMPORARILY_DISABLED`) 반영 (`Phase 14.1`) | `docs/03-features/05-ai-menu-recommendation.md`, `android/app/src/main/java/com/fridge/manager/ui/screens/TodayMenuScreen.kt` |
| 2026-12-08 | **내 냉장고 식재료 직접 선택(`selected_item_ids`)**, **냉장고에 있는 재료로만 추천(`fridge_only`, 기본 양념 화이트리스트, 가격 비교 생략, 2단계 폴백 및 `NO_FRIDGE_ONLY_MENU_FOUND` 한도 미차감)**, **실행 중 스피너·완료 시 자동 반영** 및 **유튜브 레시피 영상(`youtube_url`/`youtube_video_id`/`youtube_title`) oEmbed 검증·인앱 바로 보기** 명세 추가 (`Phase 23`) | `docs/03-features/05-ai-menu-recommendation.md` |
