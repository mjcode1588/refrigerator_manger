# 05. AI 오늘의 메뉴 추천 & 주변 마트·편의점·인터넷 쇼핑 가격 비교

> **상태**: 확정 (Final)  
> **최종 수정일**: 2026-11-30  
> **관련 문서**: [DB ERD](../02-architecture/03-database-erd.md), [REST API 명세](../02-architecture/04-api-spec.md), [장보기 리스트 명세](./04-shopping-list.md), [OCI Always Free 인프라 설계](../02-architecture/02-oci-always-free-infra.md)

---

## 1. 목적 및 핵심 사용자 시나리오

가정의 냉장고 속 보유 식재료(특히 유통기한 임박 품목)를 최대한 활용해 **오늘의 메뉴**를 추천하고,
1. 실제 조리에 참고할 수 있는 **검증된 한국어 레시피 링크**를 제공하며,
2. 레시피 재료 중 **내 냉장고에 있는 재료**는 보유 수량과 유통기한(`D-Day`)을 함께 매칭해 보여주고,
3. **냉장고에 없는 부족한 재료**는 **내 주변 오프라인 마트**, **주변 편의점(실시간 재고/가격)**, **인터넷 쇼핑(쿠팡·네이버쇼핑·컬리·이마트몰 등)** 가격 및 링크를 동시에 비교해 제공하며,
4. 부족한 재료를 버튼 한 번으로 기존 **가구 공유 장보기 리스트(Phase 6)**에 바로 추가하는 기능입니다.

---

## 2. AI 에이전트 아키텍처 (`LangGraph` + `DeepAgents` 하이브리드)

### 2.1 역할 분담
- **`LangGraph` (`StateGraph`) — 확정적 파이프라인 제어**:
  1. `load_inventory`: DB에서 가구 `ACTIVE` 재고를 조회해 유통기한 임박순으로 정리.
  2. `deep_research`: `DeepAgents` 컴파일 그래프 실행 (`OPENAI_MODEL=gpt-6-luna`).
  3. `verify_and_match`: 보유 재료의 실제 DB `item_id`·수량 재매칭, 외부 URL(`http://`, `https://`만 허용) 정제, 예상 비용 보정.
  4. `persist_result`: 최종 결과를 `menu_recommendations` 테이블에 저장.
- **`DeepAgents` (`create_deep_agent`) — 자율 리서치 및 서브에이전트 위임**:
  - **Supervisor Agent**: 냉장고 재고와 사용자 조건(인원수, 조리시간, 스타일, 제외 재료, 위치)을 분석해 아래 2개 서브에이전트에 작업 위임.
  - **`recipe_researcher`**: OpenAI Responses API 내장 `web_search`로 실제 접속 가능한 한국어 레시피와 참고 링크 탐색.
  - **`price_researcher`**: 부족 재료별 3단 가격 조회:
    - **보조 툴 (`daiso-mcp`, `https://mcp.aka.page`)**: `httpx` 경량 원격 호출(5초 타임아웃)로 **네이버 지역 검색(주변 마트 위치)** 및 **편의점(GS25·CU·세븐일레븐·이마트24) 실시간 가격·재고** 조회. 장애/지연 시 예외 없이 자동 폴백.
    - **`OpenAI web_search`**: 주변 대형마트/동네 마트 신선식품 시세 + 인터넷 쇼핑(쿠팡·네이버쇼핑·컬리·이마트몰) 최저가·배송비·구매 링크 조회.

### 2.2 OCI 1GB RAM 경량화 & 보안 원칙
- **지연 임포트(Lazy Import)**: `langgraph`/`deepagents`/`langchain-openai`는 첫 추천 요청 시점에 로드.
- **가상 파일시스템 격리**: `deepagents`는 인메모리 `StateBackend`만 사용하며 호스트 디스크/셸 실행(`execute`)을 차단.
- **비용·루프 제어**: `ai_menu_recursion_limit=15`, `ai_menu_timeout_seconds=75`, `POST /menu-recommendations` 분당 5회 Rate Limit 적용.
- **테스트 모드 & 다계층 검증**: `AI_MENU_MODE=stub`은 API 통합 테스트와 키 미설정 로컬 개발용으로 유지하며, 실제 `LangGraph` + `DeepAgents` 파이프라인의 동작·조립·툴 호출·Live 스모크 검증은 [테스팅 전략 가이드(섹션 2.4)](../04-guides/03-testing-strategy.md#24-ai-파이프라인-langgraph--deepagents-다계층-테스트-구조)의 4계층(Tier 1 ~ Tier 4) 구조를 따릅니다.

---

## 3. 데이터 모델 & 장보기 리스트 연동

- **`households` 확장**: `region_name`(예: `서울 강남구 역삼동`), `preferred_marts`(예: `이마트,홈플러스,쿠팡`) 저장.
- **`menu_recommendations`**: 가구별 추천 요청 컨텍스트(`request_context_json`)와 추천 결과(`result_json`), 사용 모델명(`model_name`)을 DB 벤더 중립 `Text`로 저장.
- **장보기 리스트 원클릭 추가 (`POST .../add-to-shopping`)**: 선택한 부족 재료를 `shopping_items`에 일괄 등록하며, 예상 가격·구매처 정보를 `memo`에 자동 기록합니다.

---

## 4. UI/UX 규칙 (Fresh Kitchen Material)

- 하단 `NavigationBar`에 4번째 탭 **`오늘의 메뉴`** (`Icons.Outlined.RestaurantMenu` / `Icons.Rounded.RestaurantMenu`) 배치.
- GPS(`ACCESS_COARSE_LOCATION`) 권한이 허용되면 현재 좌표를 전달하고, 거부/미설정 시 가구에 저장된 `region_name`으로 자동 폴백.
- 메뉴 카드 내부에 **참고 레시피 보기 링크**, **냉장고 보유 재료 칩(수량·D-Day)**, **부족 재료별 주변 마트/편의점 vs 인터넷 쇼핑 가격 비교 카드**, **장보기 리스트에 추가 CTA** 배치.

---

## 5. 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-11-30 | AI 오늘의 메뉴 추천(`LangGraph` + `DeepAgents` 하이브리드, `gpt-6-luna`, `daiso-mcp` 경량 보조 툴, 주변 마트·편의점·인터넷 쇼핑 가격 비교 및 장보기 연동) 기능 명세 최초 작성 | `docs/03-features/05-ai-menu-recommendation.md` |
| 2026-11-30 | `LangGraph` + `DeepAgents` 4계층 테스트 전략 링크 반영 (`Phase 7.1`) | `docs/03-features/05-ai-menu-recommendation.md`, `docs/04-guides/03-testing-strategy.md` |
