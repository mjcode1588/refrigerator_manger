# 📚 우리집 식재료·보관품 관리 시스템 문서 저장소

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-10  

이 디렉토리는 **냉장고, 팬트리 등 가정 내 모든 보관 장소의 식재료 및 완제품을 관리하는 시스템**의 기획·아키텍처·기능 명세·개발 가이드를 통합 관리하는 문서 저장소입니다.

---

## 🗂️ 문서 디렉토리 구조 및 통합 목차

### 01. 기획 (`01-planning/`)
| 문서 | 설명 | 상태 |
|---|---|---|
| [01-project-overview.md](./01-planning/01-project-overview.md) | 프로젝트 개요, 목표, 핵심 가치, 범위(In/Out) 및 기술 스택 요약 | 초안 |
| [02-roadmap.md](./01-planning/02-roadmap.md) | 단계별 개발 로드맵, 마일스톤 및 검증 기준 | 초안 |

### 02. 아키텍처 (`02-architecture/`)
| 문서 | 설명 | 상태 |
|---|---|---|
| [01-system-architecture.md](./02-architecture/01-system-architecture.md) | Kotlin Android + Rust(Axum + SQLx) 백엔드 + 선택 Python AI 워커(`deepagents` 위임) + PostgreSQL/SQLite 전체 시스템 구조 | 초안 |
| [02-oci-always-free-infra.md](./02-architecture/02-oci-always-free-infra.md) | OCI Always Free 무과금 인프라, VM 내 PostgreSQL(대안 Supabase) 운영, 1GB VM 메모리 예산·`py-ai` 프로필 및 CI 이미지 배포 전략 | 초안 |
| [03-database-erd.md](./02-architecture/03-database-erd.md) | DB 벤더 중립적 ERD, PostgreSQL/SQLite 호환성·마이그레이션 및 자유 트리 설계 | 초안 |
| [04-api-spec.md](./02-architecture/04-api-spec.md) | REST API 엔드포인트, 인증 헤더, 공통 응답/에러 규격 | 초안 |

### 03. 기능 명세 (`03-features/`)
| 문서 | 설명 | 상태 |
|---|---|---|
| [01-auth-and-household.md](./03-features/01-auth-and-household.md) | 가족 전용 자체 인증(아이디·비밀번호 + 등록코드) + JWT, 가구 초대 및 변경 이력 | 초안 |
| [02-storage-and-inventory.md](./03-features/02-storage-and-inventory.md) | 자유 트리 보관 장소 관리 및 식재료·완제품 재고 CRUD 명세 | 초안 |
| [03-expiry-notification.md](./03-features/03-expiry-notification.md) | 유통기한/소비기한 D-Day 정책 및 Android WorkManager 로컬 알림 명세 | 초안 |
| [04-shopping-list.md](./03-features/04-shopping-list.md) | 가구 공유 장보기 리스트 및 중복 구매 방지(구매자·구매 시각 표시) 명세 | 확정 |
| [06-item-lots.md](./03-features/06-item-lots.md) | 품목 묶음(로트) — 유통기한·개봉 상태가 다른 수량을 한 품목 안에서 관리, FIFO 소비·개봉 분할 API·Android 화면 계약 (Phase 36) | 검토 중 |
| [05-ai-menu-recommendation.md](./03-features/05-ai-menu-recommendation.md) | OpenAI·Gemini 티어드 라우팅 fast 구조화 파이프라인 기반 오늘의 메뉴 추천 명세(실제 요리 목록에서 후보 선택 2.14절, 개인정보와 외부 전송 2.15절), `deepagents` 파이프라인 Python AI 워커 위임 계약(2.6절). 위치·동네·가격 비교 기능은 제거됨(Phase 257–264) | 확정 |

### 04. 개발 및 운영 가이드 (`04-guides/`)
| 문서 | 설명 | 상태 |
|---|---|---|
| [01-backend-setup.md](./04-guides/01-backend-setup.md) | Rust(Axum + SQLx) 백엔드 개발 환경·DB(PostgreSQL/SQLite)·마이그레이션·OCI 배포 및 롤백, Python AI 워커 로컬 실행·배포 가이드 | 초안 |
| [02-android-setup.md](./04-guides/02-android-setup.md) | Kotlin + Jetpack Compose + Room + WorkManager 앱 구조 및 빌드 가이드 | 초안 |
| [03-testing-strategy.md](./04-guides/03-testing-strategy.md) | 백엔드(`cargo test`·SQLite/PostgreSQL·FastAPI↔Rust 차등 비교·AI 워커 계약 테스트) 및 Android(JVM·Room·WorkManager·Compose) 테스팅 전략 | 확정 |
| [04-artemis-wireless-testing.md](./04-guides/04-artemis-wireless-testing.md) | Google ARTEMIS + 무선 디버깅 기반 Android 실기기 자동화 테스트 가이드 | 초안 |
| [05-ui-design-guidelines.md](./04-guides/05-ui-design-guidelines.md) | UI/UX 디자인 지침(Fresh Kitchen Material) 및 Stitch MCP 선 디자인 → 후 구현 워크플로우 | 초안 |

---

## ✍️ 문서 작성 및 관리 규칙

1. **문서 상단 메타데이터 필수 기재**: 모든 문서는 최상단에 아래 형식으로 상태와 수정일을 기록합니다.
   ```markdown
   > **상태**: 초안 (Draft) | 검토 중 (Review) | 확정 (Final)  
   > **최종 수정일**: YYYY-MM-DD  
   ```
2. **상태 전이 기준**:
   - `초안 (Draft)`: 요구사항 정리 및 초기 설계 단계
   - `검토 중 (Review)`: 구현 전 세부 스펙 확인 및 보완 단계
   - `확정 (Final)`: 구현 기준점으로 합의 완료된 문서
3. **변경 시 목차 동기화**: 새 문서를 추가하거나 문서 상태가 변경되면 `docs/README.md`의 표도 함께 갱신합니다.
4. **기존 코드베이스와의 관계**: 저장소 내 기존 코드(`backend/`, `front/`)와 Phase 25 이전 FastAPI 서버(`legacy/fastapi-server/`)는 참고·롤백용으로 활용하며, 모든 신규 개발은 `docs/`에 정의된 설계를 단일 기준(Single Source of Truth)으로 삼습니다. 단, Phase 26부터 `legacy/fastapi-server/app/worker.py`는 `deepagents` 파이프라인을 실행하는 **Python AI 워커**로 실제 배포(Compose 프로필 `py-ai`, 선택)되므로, 워커 관련 코드는 [AI 명세 2.6절](./03-features/05-ai-menu-recommendation.md) 계약을 기준으로 유지보수합니다.

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2027-01-01 | 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침 | (문서) |
| 2026-12-09 | Phase 26 Python AI 워커 반영 — 아키텍처·인프라·AI 명세·백엔드 가이드·테스팅 전략 설명 갱신, `legacy/fastapi-server/`가 참고·롤백용뿐 아니라 AI 워커(`app/worker.py`, `py-ai` 프로필)로도 사용됨을 명시 | `docs/README.md` |
| 2026-12-09 | Phase 25 백엔드 Rust 전환에 맞춰 아키텍처·인프라·ERD·AI 명세·백엔드 가이드·테스팅 전략 문서 설명 갱신(Oracle ADB·LangGraph/DeepAgents·pytest 표현 제거), `legacy/fastapi-server/` 관계 명시 | `docs/README.md` |
