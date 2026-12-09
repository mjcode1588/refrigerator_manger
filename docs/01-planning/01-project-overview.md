# 01. 프로젝트 개요 (Project Overview)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-09  
> **관련 문서**: [개발 로드맵](./02-roadmap.md), [전체 시스템 아키텍처](../02-architecture/01-system-architecture.md)

---

## 1. 프로젝트 배경 및 목적

가정 내 냉장고, 김치냉장고, 팬트리, 베란다 등 여러 보관 장소에 흩어져 있는 **식재료와 완제품(가공식품·음료·생활 식료품 등)**은 위치와 유통기한을 한눈에 파악하기 어려워 중복 구매나 폐기로 이어지기 쉽습니다.

본 프로젝트는 **가족 및 동거인이 함께 가정 내 모든 보관 장소의 재고와 유통기한(소비기한)을 체계적으로 관리**할 수 있는 모바일 중심의 재고 관리 시스템을 구축하는 것을 목표로 합니다.

---

## 2. 핵심 가치 및 설계 원칙

1. **유연한 보관 장소 계층화**: 냉장고뿐만 아니라 팬트리, 다용도실, 서랍 칸까지 사용자가 원하는 깊이로 자유롭게 트리 구조를 구성할 수 있습니다.
2. **놓치지 않는 기한 관리**: 유통기한/소비기한 D-Day를 직관적으로 시각화하고, 외부 푸시 서버 비용 없이 Android 로컬 알림(`WorkManager`)으로 임박 품목을 안내합니다.
3. **가족/동거인 실시간 협업**: 초대 코드를 통해 가족 구성원이 하나의 가구(Household) 공간을 공유하고, 누가 어떤 품목을 추가·소비·폐기했는지 변경 이력을 투명하게 확인합니다.
4. **무과금(Zero-Cost) 및 DB 유연성**: Oracle Cloud(OCI) **Always Free** VM을 기반으로 운영하며, 데이터베이스 계층을 추상화하여 **PostgreSQL**(VM 내 Docker 또는 Supabase Free)과 개발용 **SQLite**를 환경 설정만으로 선택·교체할 수 있도록 설계합니다. (OCI Autonomous DB는 Phase 25에서 지원 종료)

---

## 3. 기술 스택 요약

| 영역 | 기술 스택 | 선정 이유 |
|---|---|---|
| **Client (1단계 실험)** | 경량 웹 프론트엔드 (Next.js 또는 정적 HTML/JS 프로토타입) | 안드로이드 개발 전 핵심 도메인(트리 보관 장소·재고·가구 공유) 및 API 빠른 검증 |
| **Client (2단계 본 개발)** | Kotlin, Jetpack Compose, MVVM/Clean Architecture, Room, WorkManager | 최신 Android 표준 UI, 로컬 캐싱 및 오프라인/로컬 알림 최적화 |
| **Backend API** | Rust, Axum 0.8, SQLx 0.9, tokio (Phase 25부터; 기존 FastAPI 서버는 `legacy/fastapi-server/`에 보존) | 1GB RAM VM에서 낮은 상주 메모리·빠른 기동, 기존 REST 계약 그대로 유지 |
| **Database** | **PostgreSQL 16**(운영: VM 내 Docker / 대안: Supabase) + **SQLite**(개발·테스트) | `DB_PROVIDER`·`DATABASE_URL` 환경 변수만으로 전환 (ANSI SQL 표준 준수) |
| **Authentication** | Google / Kakao 소셜 로그인 + 자체 JWT (Access/Refresh) | 간편한 모바일/웹 로그인 경험 및 Stateless API 인증 |
| **Infrastructure** | OCI Compute VM (Always Free) + Docker Compose(Caddy·API·PostgreSQL) (대안 DB: Supabase Free) | 월 0원 무과금 운영 보장 |

---

## 4. 프로젝트 범위 (Scope)

### 4.1 1단계 구현 범위 (백엔드 + 웹 기능 실험 MVP)
- **인증 및 가구 공유**: Google/Kakao 소셜 로그인(또는 개발용 테스트 로그인), 가구 생성 및 초대 코드 참여, 구성원 관리, 재고 변경 이력 조회
- **자유 트리 보관 장소 관리**: 무제한 깊이의 보관 장소(냉장고, 팬트리, 선반, 칸 등) 생성·수정·이동·삭제
- **품목(식재료/완제품) 재고 관리**: 품목 등록, 수량/단위 조정, 보관 장소 이동, 소비/폐기 상태 처리, 검색 및 필터링
- **유통기한 D-Day 관리**: D-Day 상태 분류(만료/임박/여유) 및 임박 목록 조회
- **경량 웹 프론트엔드**: 위 핵심 API 및 UX 흐름을 빠르게 실험·검증하기 위한 웹 프로토타입 UI
- **OCI Always Free 배포**: 백엔드 API 서버 배포(Phase 25부터 Rust) 및 PostgreSQL 연동

### 4.2 2단계 구현 범위 (Kotlin Android 본 개발)
- **Android 네이티브 앱**: Jetpack Compose UI, Room 로컬 캐시, OkHttp JWT 자동 갱신
- **기기 로컬 알림**: Android `WorkManager` 기반 주기적 유통기한 임박 로컬 알림

### 4.3 향후 확장 고려 (Backlog)
- AI 사진/영수증 자동 인식 및 바코드 스캔 등록
- 보유 재고 기반 레시피 추천 및 장보기(쇼핑) 리스트 연동
- 소비/폐기 통계 대시보드
- Firebase Cloud Messaging(FCM) 기반 실시간 가족 변경 푸시 알림

---

## 5. 주요 사용자 시나리오

1. **장보기 후 정리**: 마트에서 사 온 식재료와 완제품을 앱에서 `주방 > 양문형 냉장고 > 냉장실 > 문쪽 선반` 또는 `팬트리 > 2단 선반`에 유통기한과 함께 빠르게 등록한다.
2. **유통기한 임박 확인**: 아침마다 Android 기기 로컬 알림으로 D-3 이내 임박 품목 요약 알림을 받고, 오늘 소비할 식재료를 결정한다.
3. **가족 공동 관리**: 배우자가 우유를 다 마시고 앱에서 '소비 완료' 처리하면, 변경 이력에 기록되어 다른 가족이 마트에서 장을 볼 때 재고 부족을 바로 확인한다.

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-12-09 | Phase 25 백엔드 Rust 전환 반영 — 기술 스택(Backend: Rust/Axum/SQLx, Database: PostgreSQL + SQLite) 갱신 및 Oracle ADB 지원 종료 명시 | `docs/01-planning/01-project-overview.md` |
