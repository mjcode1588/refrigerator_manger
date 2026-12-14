# 🧊 냉장고 관리 (Refrigerator Manager)

스마트한 냉장고 재료 관리 웹 애플리케이션입니다. AI 기반 재료 인식과 레시피 추천 기능을 통해 효율적인 식재료 관리를 도와드립니다.

![Status](https://img.shields.io/badge/status-in%20development-yellow)
![License](https://img.shields.io/badge/license-MIT-blue)

---

## ✨ 주요 기능

- 🥬 **재료 관리**: 냉장고 속 재료를 손쉽게 등록하고 관리
- 📸 **AI 재료 인식**: 이미지를 통한 자동 재료 인식 (Gemini AI)
- ⏰ **유통기한 알림**: 유통기한 임박 재료 자동 알림
- 🍳 **레시피 추천**: 보유 재료 기반 레시피 추천
- 👨‍👩‍👧‍👦 **가족 공유**: 가족 구성원과 냉장고 공유
- 📊 **통계 대시보드**: 재료 사용 패턴 분석

---

## 🛠️ 기술 스택

### Frontend
| 기술 | 버전 | 설명 |
|------|------|------|
| Next.js | 16.x | React 프레임워크 |
| React | 19.x | UI 라이브러리 |
| TypeScript | 5.x | 타입 안전성 |
| TanStack Query | 5.x | 서버 상태 관리 |
| Zustand | 5.x | 클라이언트 상태 관리 |

### Backend (`server/`)
| 기술 | 버전 | 설명 |
|------|------|------|
| Rust | stable (edition 2024) | 백엔드 언어 (크레이트 `fridge-server`) |
| Axum | 0.8 | 웹 프레임워크 (tokio 비동기 런타임) |
| SQLx | 0.9 | DB 접근 및 SQL 마이그레이션 (`server/migrations/`, Alembic `alembic_version` 호환) |
| PostgreSQL | 16 | 운영 데이터베이스 (VM 내 Docker 또는 Supabase) |
| SQLite | 3 | 로컬 개발·테스트 데이터베이스 |

> Phase 25(2026-12-09)에 FastAPI 백엔드를 Rust로 전환했습니다. 기존 FastAPI 서버는 `legacy/fastapi-server/`에 참고·롤백용으로 보존되어 있으며 API 서버로는 배포하지 않습니다. 자세한 내용은 [백엔드 개발·배포 가이드](docs/04-guides/01-backend-setup.md)를 참고하세요.
>
> Phase 26부터 같은 코드베이스의 `app/worker.py`는 Rust로 포팅하지 않은 AI 메뉴 추천 `deepagents`(LangGraph + DeepAgents) 파이프라인을 실행하는 **Python AI 워커**로도 사용됩니다. 워커는 내부 네트워크 전용이며 Compose 프로필 `py-ai`로 선택 기동합니다(기본 비활성, 워커가 없으면 Rust가 `fast` 파이프라인으로 폴백). 자세한 내용은 [백엔드 가이드 9절](docs/04-guides/01-backend-setup.md#9-python-ai-워커-phase-26-deepagents-위임)을 참고하세요.

### Infrastructure
| 기술 | 설명 |
|------|------|
| Docker | 컨테이너화 (멀티스테이지 `server/Dockerfile`) |
| Docker Compose | 멀티 컨테이너 오케스트레이션 (`server/compose.prod.yml`: API + Caddy + PostgreSQL, 선택 Python AI 워커 `py-ai`) |
| OCI Always Free | Compute VM 무과금 운영 |
| GitHub Actions | `cargo fmt`/`clippy`/`test` + AI 워커 `ruff`/`pytest` 검증 후 이미지 빌드·배포 (`.github/workflows/deploy-server.yml`) |

---

## 📁 프로젝트 구조

```
refrigerator_manger/
├── 📂 server/                  # Rust 백엔드 (Axum + SQLx) — 운영 API 서버
│   ├── 📂 src/                # 라우터(routes), 서비스, DB, AI 메뉴 추천, 설정
│   ├── 📂 migrations/         # postgres/ · sqlite/ SQL 마이그레이션 (0001~0011)
│   ├── 📂 tests/              # 통합 테스트 (cargo test)
│   ├── 📂 ampere-watcher/     # OCI Ampere(A1) 자리 감시 서비스
│   ├── 📄 Cargo.toml
│   ├── 📄 Dockerfile          # 멀티스테이지 이미지 빌드
│   ├── 📄 compose.prod.yml    # 운영 Docker Compose (api + caddy + postgres, 선택 ai-worker)
│   ├── 📄 Caddyfile
│   └── 📄 .env.example
├── 📂 android/                 # Kotlin + Jetpack Compose Android 앱
├── 📂 web-proto/               # 기능 실험용 경량 웹 프로토타입
├── 📂 legacy/fastapi-server/   # Phase 25 이전 FastAPI 백엔드 (참고·롤백용) + Phase 26 Python AI 워커(app/worker.py, py-ai 프로필)
├── 📂 scripts/                 # 운영 스크립트 (DB 백업, 인박스, FastAPI↔Rust 차등 비교 등)
├── 📂 tools/android-api-contract/ # 앱 ApiService·DTO ↔ 서버 계약 E2E (JVM, Android SDK 불필요)
├── 📂 docs/                    # 설계·명세·가이드 문서 (단일 기준)
├── 📂 backend/, front/         # 초기 저장소 코드 (참고용)
├── 📄 docker-compose.yml       # 초기 backend/front용 Compose (참고용)
├── 📄 Agents.md                # 작업·문서 관리 지침
└── 📄 README.md
```

---

## 🚀 시작하기

### 사전 요구사항

- [Docker](https://www.docker.com/get-started) & Docker Compose
- [Git](https://git-scm.com/)

### 1. 저장소 클론

```bash
git clone https://github.com/your-username/refrigerator_manger.git
cd refrigerator_manger
```

### 2. 환경변수 설정

```bash
# .env.example을 복사하여 .env 파일 생성
cp .env.example .env

# 필요에 따라 .env 파일 수정
# 특히 프로덕션 환경에서는 아래 값들을 반드시 변경하세요:
# - POSTGRES_PASSWORD
# - JWT_SECRET_KEY
# - GEMINI_API_KEY (AI 기능 사용 시)
```

### 3. Docker Compose로 실행

> 저장소 루트의 `docker-compose.yml`은 초기 `backend/`·`front/` 코드용(참고용)입니다. 운영 백엔드(Rust `server/`)는 아래 [개발 환경](#-개발-환경)의 `cargo run` 또는 `server/compose.prod.yml`로 실행합니다.

```bash
# 빌드 및 실행 (백그라운드)
docker-compose up -d --build

# 로그 확인
docker-compose logs -f

# 서비스 중지
docker-compose down

# 볼륨 포함 완전 삭제
docker-compose down -v
```

### 4. 접속

| 서비스 | URL |
|--------|-----|
| 🌐 Frontend | http://localhost:3000 |
| 🔧 Backend API | http://localhost:8000 |
| ❤️ 헬스체크 (Rust 서버) | http://localhost:8000/api/v1/health |

---

## 🧪 개발 환경

### 로컬에서 개발하기

#### Backend (Rust)

```bash
cd server

# Rust 툴체인 설치 (최초 1회): https://rustup.rs
# 환경변수 파일 생성 (기본: SQLite ./local_dev.db)
cp .env.example .env

# 개발 서버 실행 (.env 로드 → 마이그레이션 자동 적용 → http://localhost:8000)
cargo run

# 마이그레이션만 실행
cargo run -- migrate
```

#### Frontend (Node.js)

```bash
cd front

# 의존성 설치
npm install

# 개발 서버 실행
npm run dev
```

### 테스트 실행

```bash
# Backend 테스트 (SQLite)
cd server
cargo test

# Backend 테스트 (PostgreSQL, 테스트마다 새 DB 생성)
TEST_PG_URL=postgres://postgres@localhost:5432 cargo test

# Backend 린트
cargo fmt --all -- --check
cargo clippy --all-targets -- -D warnings

# Frontend 테스트
cd front
npm test
```

---

## 📝 API 문서

API 계약은 [REST API 명세](docs/02-architecture/04-api-spec.md)를 기준으로 합니다(Rust 서버는 Swagger UI를 제공하지 않습니다). 모든 경로는 `/api/v1` 접두사를 사용합니다.

### 주요 API 엔드포인트

| 메서드 | 엔드포인트 | 설명 |
|--------|-----------|------|
| `GET` | `/api/v1/health` | 서버·DB 상태, 점검 모드, 최소/최신 앱 버전 |
| `POST` | `/api/v1/auth/register` | 가족 등록코드 기반 회원가입 |
| `POST` | `/api/v1/auth/login` | 로그인 (JWT 발급) |
| `POST` | `/api/v1/auth/refresh` | 토큰 갱신 (Refresh Token Rotation) |
| `GET` | `/api/v1/households/{household_id}/locations` | 보관 장소 트리 조회 |
| `GET` | `/api/v1/households/{household_id}/items` | 품목 목록 조회 |
| `GET` | `/api/v1/households/{household_id}/items/expiring` | 유통기한 임박/만료 품목 |
| `GET` | `/api/v1/households/{household_id}/shopping-items` | 가구 공유 장보기 리스트 |
| `POST` | `/api/v1/households/{household_id}/menu-recommendations` | AI 오늘의 메뉴 추천 |

---

## 🔧 환경변수 (Backend `server/.env`)

| 변수명 | 설명 | 기본값 |
|--------|------|--------|
| `DB_PROVIDER` | DB 종류 (`sqlite` / `postgres` / `supabase`) | `sqlite` |
| `DATABASE_URL` | DB 연결 URL (`postgresql+psycopg://...`, `postgres://...`, `sqlite:///./local_dev.db`) | `sqlite:///./local_dev.db` |
| `HOST` / `PORT` | 서버 바인딩 주소·포트 | `0.0.0.0` / `8000` |
| `JWT_SECRET_KEY` | JWT 서명 키 (운영 시 32자 이상 필수) | 개발용 기본값 |
| `ALLOW_DEV_LOGIN` | 체험 로그인 허용 (운영 시 `false` 필수) | `true` |
| `AI_MENU_MODE` | AI 메뉴 추천 모드 (`live` / `stub`) | `live` |
| `OPENAI_API_KEY` / `GEMINI_API_KEY` | AI 메뉴 추천용 API 키 | - |
| `RUST_LOG` | 로그 레벨 | `info,sqlx=warn,tower_http=warn` |

전체 환경변수 목록은 [server/.env.example](server/.env.example)을 참조하세요.

---

## 🤝 기여하기

1. 이 저장소를 Fork 합니다
2. Feature 브랜치를 생성합니다 (`git checkout -b feature/amazing-feature`)
3. 변경사항을 커밋합니다 (`git commit -m 'Add amazing feature'`)
4. 브랜치에 Push 합니다 (`git push origin feature/amazing-feature`)
5. Pull Request를 생성합니다

---

## 📄 라이선스

이 프로젝트는 MIT 라이선스 하에 배포됩니다. 자세한 내용은 [LICENSE](LICENSE) 파일을 참조하세요.

---

## 📞 문의

프로젝트에 대한 문의사항이 있으시면 이슈를 등록해주세요.

---

<p align="center">
  Made with ❤️ by Refrigerator Manager Team
</p>
