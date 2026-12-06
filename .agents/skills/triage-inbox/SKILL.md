---
name: triage-inbox
description: >-
  앱에서 서버로 올라온 기능 제안·개발 메모(diagnostics_local/feature_requests.md)와
  원격 진단 리포트(diagnostics_local/latest_reports.md)를 분석해 docs/ 문서화(Phase 등록·디버깅 계획) 후
  사용자 승인에 따라 구현·디버깅·완료(--done) 처리하는 표준 워크플로우.
---

# Fridge Inbox Triage & Docs-First Workflow

## 언제 사용하는가
- `SessionStart` 훅(`[Fridge Inbox 자동 점검 결과]`)이 미완료 기능 제안이나 진단 리포트를 감지했을 때
- 사용자가 "앱에서 올린 거 확인해줘", "메모/진단 로그 보고 개발해줘", "인박스 정리해줘"라고 요청할 때

## 실행 절차 (`AGENTS.md` Docs-First + 비용 최적화 준수)

### 1단계: 인박스 분석 및 `docs/` 문서화 — **경량 모델(`flash_lite`) 위임 필수**
토큰 비용을 최소화하기 위해 **인박스 조회·분류·`docs/` 문서 초안 작성 및 `02-roadmap.md` Phase 등록까지는 반드시 가장 가벼운 모델(`Model="flash_lite"`) 서브에이전트에게 위임**합니다.

- `invoke_subagent` 호출 규격:
  - `TypeName`: `"self"`
  - `Model`: `"flash_lite"` (가장 가볍고 저렴한 모델 고정)
  - `Role`: `"Inbox Docs Drafter"`
  - `Prompt`에 포함할 작업:
    1. `diagnostics_local/feature_requests.md` 및 `diagnostics_local/latest_reports.md` 읽기 (없으면 `python scripts/fetch_feedback.py` / `fetch_diagnostics.py` 실행 안내)
    2. 항목 분류:
       - **기능 제안 / 화면 개선 (`FEATURE`, `UI`)**: 관련 `docs/` 설계 문서(`02-architecture/`, `03-features/`) 확인 후 변경 범위 정리
       - **불편·버그 / 진단 리포트 (`BUG`, `latest_reports.md`)**: Request ID, HTTP 코드, 예외 유형, 앱 버전 기반으로 원인 후보 및 디버깅 체크리스트 정리
    3. `docs/01-planning/02-roadmap.md`에 새 Phase(또는 세부 체크리스트) 초안 등록 및 필요한 `docs/` 명세 선 업데이트 (**코드 파일은 절대 수정하지 않음**)
    4. 정리된 Phase 요약과 사용자 확인이 필요한 결정 사항만 간결히 반환

### 2단계: 사용자 승인 후 구현 · 디버깅 · 완료 처리 (메인 모델 수행)
- 1단계 문서화 결과를 사용자에게 보고하고, **명시적인 구현/수정 지시를 받은 경우에만** 메인 모델이 갱신된 `docs/`를 기준으로 코드 구현·디버깅 및 자동화 테스트(`pytest`, `ruff`, Gradle `testDebugUnitTest`/`assembleDebug`)를 수행합니다.
- 완료된 기능 제안 항목은 아래 명령으로 서버 상태를 `DONE`으로 갱신해 앱 화면에서도 `완료` 배지가 뜨게 합니다:
  ```powershell
  python scripts/fetch_feedback.py --done <ID>
  ```
- `docs/01-planning/02-roadmap.md` 체크리스트 `[x]` 및 변경 이력을 최신화합니다.
