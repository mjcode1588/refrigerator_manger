# 01. 백엔드 개발 및 배포 가이드 (Rust Axum + SQLx / PostgreSQL · SQLite)

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-22  
> **관련 문서**: [OCI Always Free 및 무료 DB 인프라 설계](../02-architecture/02-oci-always-free-infra.md), [DB ERD 및 호환성 설계](../02-architecture/03-database-erd.md), [테스팅 전략](./03-testing-strategy.md), [개발 로드맵 Phase 25](../01-planning/02-roadmap.md)

> [!NOTE]
> **Phase 25(2026-12-09)부터 백엔드는 Rust 크레이트 `fridge-server`(`server/`)입니다.** 기존 FastAPI 서버는 `legacy/fastapi-server/`로 이동해 참조·롤백용으로 보존하며 API 서버로는 배포하지 않습니다. REST 계약(`/api/v1/...` 경로·JSON 필드·에러 코드·상태 코드)과 환경 변수 이름·기본값은 그대로 유지됩니다.
> **Phase 26부터** 같은 코드베이스의 `app/worker.py`는 Rust로 포팅하지 않은 `deepagents` 파이프라인을 실행하는 **Python AI 워커**로 선택 배포됩니다(Compose 프로필 `py-ai`, 9절).

---

## 1. 백엔드 기술 스택

| 항목 | 라이브러리 / 도구 | 비고 |
|---|---|---|
| 언어 / 런타임 | Rust (stable, edition 2024) + `tokio` | ARM64(`A1.Flex`) 및 x86_64 호환, 단일 정적 바이너리 `fridge-server` |
| Web Framework | `axum` 0.8, `tower-http` | 라우터·멀티파트 업로드, CORS·Gzip·요청 크기 제한·Request-ID 미들웨어 |
| DB 접근 & 마이그레이션 | `sqlx` 0.9 (PostgreSQL + SQLite) | `server/migrations/{postgres,sqlite}/NNNN_*.sql` + 자체 실행기(`src/db/migrate.rs`, Alembic `alembic_version` 호환) |
| Auth / Security | `jsonwebtoken`, `scrypt`(기존 해시 호환), `sha2`, `subtle` | 자체 JWT 발급·검증, 레이트리밋·프록시 신뢰 대역(`ipnet`) |
| 외부 HTTP | `reqwest` (rustls) | OpenAI Chat Completions·Gemini REST·YouTube(Data API·oEmbed) 호출 (`daiso-mcp` 호출은 Phase 262·264에서 제거) |
| 직렬화 / 검증 | `serde`, `serde_json`, `serde_path_to_error` | 요청 검증 실패 시 기존과 같은 `422` `{"detail": [...]}` 형식 |
| 로깅 | `tracing`, `tracing-subscriber` | `RUST_LOG`(기본 `info,sqlx=warn,tower_http=warn`) |
| Testing | `cargo test` (`#[tokio::test]` 통합 테스트, `server/tests/`) | SQLite 인메모리 기본, `TEST_PG_URL` 지정 시 PostgreSQL |

### 1.1 주요 디렉토리
```text
server/
├── Cargo.toml / Cargo.lock
├── Dockerfile                 # 멀티스테이지(rust:1-slim-trixie → debian:trixie-slim)
├── compose.prod.yml           # api(fridge-server:latest) + caddy + postgres(local-db) + ampere-watcher
│                              # + ai-worker(py-ai, ../legacy/fastapi-server/Dockerfile.worker)
├── Caddyfile
├── .env.example
├── migrations/
│   ├── postgres/0001_initial_schema.sql … 0011_add_ai_usage_logs.sql
│   └── sqlite/0001_initial_schema.sql … 0011_add_ai_usage_logs.sql
├── src/
│   ├── main.rs                # 기동·마이그레이션 재시도·`migrate`/`healthcheck` 서브커맨드
│   ├── config.rs              # 환경 변수 → Settings (FastAPI Settings와 동일 키·기본값)
│   ├── db/                    # PostgreSQL/SQLite 공용 DB 계층, 마이그레이션 실행기
│   ├── routes/                # auth, households, categories, locations, items, activities, media,
│   │                          # shopping_items, menu_recommendations, diagnostics, feedback, releases, health
│   ├── services/              # 보관 장소 트리·활동 로그·미디어·진단 등 도메인 로직
│   ├── ai/                    # 메뉴 추천 fast/stub 파이프라인, LLM 클라이언트, Phase 24 쿼터·라우팅
│   ├── auth.rs / security.rs / rate_limit.rs / error.rs / jobs.rs (주기 정리 작업)
└── tests/                     # 통합 테스트 (195개, 단위 테스트 포함)
```

---

## 2. 로컬 개발 환경

### 2.1 툴체인 설치
```bash
# rustup으로 stable 툴체인 설치 (rustfmt, clippy 포함)
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
rustup component add rustfmt clippy
rustc --version   # edition 2024 지원(1.85+) 필요
```

### 2.2 `.env` 준비 및 실행
```bash
cd server
cp .env.example .env          # 기본값: DB_PROVIDER=sqlite, DATABASE_URL=sqlite:///./local_dev.db
cargo run                     # .env를 읽고 마이그레이션 적용 후 http://0.0.0.0:8000 기동
curl http://127.0.0.1:8000/api/v1/health
```
- 설정은 작업 디렉터리의 `.env`를 먼저 읽고, 실제 환경 변수가 있으면 그것이 우선합니다(키는 대소문자 구분 없음).
- AI 키 없이 메뉴 추천을 확인하려면 `.env`에 `AI_MENU_MODE=stub`을 지정합니다.
- 서브커맨드:
  - `cargo run -- migrate` (운영: `fridge-server migrate`): 마이그레이션만 수행하고 종료
  - `fridge-server healthcheck`: `GET http://127.0.0.1:${PORT}/api/v1/health` 호출 결과로 종료 코드 반환 (컨테이너 `HEALTHCHECK`용)

> [!NOTE]
> Rust 서버는 Swagger UI(`/docs`)·ReDoc·OpenAPI JSON을 제공하지 않습니다. API 계약은 [REST API 명세](../02-architecture/04-api-spec.md)를 기준으로 합니다.

### 2.3 코드 품질 명령 (CI와 동일)
```bash
cd server
cargo fmt --all -- --check
cargo clippy --all-targets --locked -- -D warnings
cargo test --locked                                              # SQLite
TEST_PG_URL=postgres://postgres@localhost:5432 cargo test        # 테스트마다 새 PostgreSQL DB 생성
```
테스트 구성과 FastAPI ↔ Rust 차등 비교 하네스는 [테스팅 전략](./03-testing-strategy.md#2-백엔드-테스팅-rust-axum--cargo-test)을 참고합니다.

---

## 3. DB 연결 (`DB_PROVIDER` 기반)

Rust 서버는 **PostgreSQL**(VM 내 Docker `local-db` 프로필 또는 Supabase)과 **SQLite**(개발·테스트)를 지원합니다.

| `DB_PROVIDER` | 용도 | `DATABASE_URL` 예시 |
|---|---|---|
| `sqlite` (기본) | 로컬 개발·테스트 | `sqlite:///./local_dev.db`, `sqlite://./local_dev.db`, `sqlite::memory:` |
| `postgres` | VM 내 Docker PostgreSQL (`COMPOSE_PROFILES=local-db`) | `postgresql+psycopg://fridge_user:fridge_password@postgres:5432/fridge` 또는 `postgres://...` |
| `supabase` | Supabase Free Tier PostgreSQL | `postgresql+psycopg://postgres.<ref>:<pw>@aws-0-ap-northeast-2.pooler.supabase.com:5432/postgres?sslmode=require` |

- **URL 형식 호환**: 기존 `.env`를 그대로 쓰도록 SQLAlchemy 형식(`postgresql+psycopg://`, `sqlite:///./x.db`)과 일반 `postgres://` URL을 모두 받습니다(드라이버 접미사는 자동 제거).
- **Supabase Pooler**: OCI VM이 IPv4 전용일 수 있으므로 Supabase 대시보드 > **Connect**의 **Session Pooler(`5432`)** 또는 **Transaction Pooler(`6543`)** 문자열을 사용합니다. Transaction Pooler 사용 시 `SUPABASE_USE_TRANSACTION_POOLER=true`로 설정하면 SQLx Prepared Statement 캐시를 끕니다(`statement_cache_capacity(0)`).
- **커넥션 풀**: 최대 연결 수 = `DB_POOL_SIZE + DB_MAX_OVERFLOW` (기본 5 + 5, 무료 티어 보호).
- **Oracle ADB 지원 종료**: `DB_PROVIDER=oracle`이면 기동 시 오류로 종료합니다. `ORACLE_WALLET_*` 변수는 무시됩니다.

> [!CAUTION]
> `.env`, Supabase DB 비밀번호, JWT 시크릿은 절대 Git 저장소에 커밋하지 않습니다(`.gitignore` 등록).

---

## 4. 환경 변수

환경 변수 이름과 기본값은 FastAPI 서버와 동일합니다(`server/src/config.rs`, 전체 목록은 `server/.env.example`). Rust 서버에서 새로 쓰거나 의미가 바뀐 항목은 아래와 같습니다.

| 변수 | 기본값 | 설명 |
|---|---|---|
| `HOST` | `0.0.0.0` | 바인딩 주소 (기존 uvicorn `--host` 대체) |
| `PORT` | `8000` | 바인딩 포트 (기존 uvicorn `--port` 대체) |
| `FORWARDED_ALLOW_IPS` | `172.16.0.0/12` | `X-Forwarded-For`를 신뢰할 프록시 CIDR(쉼표 구분). 기존 `entrypoint.sh`의 uvicorn `--forwarded-allow-ips` 대체 |
| `AUTH_HASH_MAX_CONCURRENCY` | `2` | 가입·로그인 비밀번호 해시·검증 동시 실행 상한(scrypt 1회 약 16MiB). 5초 안에 차례가 오지 않으면 `503 AUTH_BUSY` (Phase 90) |
| `RATE_LIMIT_MEDIA_UPLOAD_URL_PER_MINUTE` | `20` | 사진 업로드 주소 발급(`POST /items/photo-upload-url`) IP당 분당 횟수 (Phase 129) |
| `MEDIA_MAX_PENDING_KEYS_PER_HOUSEHOLD` | `20` | 가구당 아직 품목에 쓰이지 않은 만료 전 업로드 키 상한(사진 1장에 키 2개). 넘으면 `409 MEDIA_UPLOAD_LIMIT_REACHED`, `0`이면 끔 (Phase 129) |
| `MEDIA_MAX_PHOTOS_PER_HOUSEHOLD` | `2000` | 가구당 사진(상세·미리보기 중 하나라도) 있는 품목 수 상한. 넘으면 `409 MEDIA_QUOTA_EXCEEDED`, `0`이면 끔 (Phase 129) |
| `ACTIVITY_LOG_RETENTION_DAYS` | `365` | 이보다 오래된 활동 기록을 주기 정리에서 500행씩 삭제, `0`이면 끔 (Phase 129) |
| `FEATURE_REQUEST_RETENTION_DAYS` | `365` | 처리 완료(`DONE`)로 바뀐 뒤(`updated_at`) 이 기간이 지난 의견을 주기 정리에서 500행씩 삭제(`OPEN`·`IN_PROGRESS`는 남김), `0`이면 끔 (Phase 129) |
| `IDEMPOTENCY_KEY_RETENTION_HOURS` | `24` | 생성 요청 중복 방지 키(`Idempotency-Key`) 보존 시간. 이 시간 안에 같은 키로 다시 온 생성 요청은 처음 응답을 돌려주고, 지난 키는 주기 정리에서 500행씩 삭제, `0` 이하면 지우지 않음 (Phase 137) |
| `SERVER_MAX_CONCURRENT_REQUESTS` | `64` | 앱 전체 동시 처리 API 요청 상한. 넘으면 기다리지 않고 `503 SERVER_BUSY`, `/health`는 제외, `0`이면 끔 (Phase 129). PostgreSQL 연결 대기(`acquire_timeout`)는 10초 |
| `OPENAI_BASE_URL` | `https://api.openai.com/v1` | OpenAI Chat Completions 기본 URL |
| `GEMINI_BASE_URL` | `https://generativelanguage.googleapis.com/v1beta` | Gemini REST 기본 URL |
| `RUST_LOG` | `info,sqlx=warn,tower_http=warn` | 로그 레벨 (`tracing` EnvFilter 문법) |
| `LOG_LEVEL` | `INFO` | (Python 워커가 읽음) 워커 로그 수준(`logging.basicConfig`, 형식 `시각 수준 로거 메시지`). 운영 compose는 넘기지 않아 INFO (Phase 119) |
| `AI_MENU_PIPELINE` | `fast` | `fast`는 Rust가 직접 실행. `deepagents`는 `PY_AI_WORKER_URL`이 설정된 경우 Python AI 워커에 위임하고, 미설정이면 경고 로그 후 `fast`로 실행 (Phase 26) |
| `AI_MENU_RECURSION_LIMIT` | `15` | deepagents 전용 — Python AI 워커가 사용(Rust 서버는 사용하지 않음) |
| `PY_AI_WORKER_URL` | (빈 값) | Python AI 워커 기본 URL (Compose: `http://ai-worker:8100`, 로컬: `http://127.0.0.1:8100`). 비어 있으면 워커 위임 비활성 |
| `PY_AI_WORKER_TOKEN` | (빈 값) | Rust ↔ 워커 공유 비밀(`X-Worker-Token` 헤더). 운영에서 URL 설정 시 필수 |
| `PY_AI_WORKER_TIMEOUT_SECONDS` | `120` | 워커 호출 타임아웃(초). 초과 시 사용량을 예약 추정치로 기록하고 `fast` 폴백 (Phase 56) |
| `PY_AI_WORKER_MAX_CONCURRENCY` | `1` | (Python 워커가 읽음) 워커 프로세스 동시 실행 추천 수(1~16). 넘으면 기다리지 않고 `503 WORKER_BUSY` → Rust가 `fast`로 대체 (Phase 87) |
| `PY_AI_WORKER_MAX_BODY_BYTES` | `2097152` | (Python 워커가 읽음) 워커 요청 본문 상한(바이트, 기본 2MB). 넘으면 본문을 읽기 전에 `413 PAYLOAD_TOO_LARGE` (Phase 87) |
| `AI_MENU_JOB_DEADLINE_SECONDS` | `240` | AI 메뉴 추천 작업 1건 전체 제한 시간(초, 워커·`fast` 폴백 포함). 오래된 작업 정리 기준(5분)보다 30초 이상 짧게 자동 보정(최대 270). 초과 시 `FAILED`·`504 AI_TIMEOUT` (Phase 56) |
| `DB_PROVIDER` | `sqlite` | `sqlite` / `postgres` / `supabase` (`oracle` 불가) |
| `CORS_ALLOW_ORIGINS` | `http://localhost:3000,http://localhost:5173` | 쉼표 구분 허용 Origin. 값에 `*`가 있으면 **요청 Origin을 반사**합니다(Phase 34 — 이전에는 `*`로 기동 시 panic). 이때 `Access-Control-Allow-Credentials`는 보내지 않습니다(Phase 71, 인증은 Bearer 토큰). 목록으로 지정한 Origin에는 계속 허용합니다. Android 앱은 CORS와 무관 |

```env
# 운영 예시 (server/.env)
APP_ENV=production
COMPOSE_PROFILES=local-db
DB_PROVIDER=postgres
DATABASE_URL=postgresql+psycopg://fridge_user:<password>@postgres:5432/fridge
JWT_SECRET_KEY=<32자 이상 랜덤 문자열>
ALLOW_DEV_LOGIN=false
SITE_ADDRESS=myfridges.duckdns.org
```

> **`.env` 중복 키 금지 (Phase 34)**: 같은 키가 두 번 있으면 마지막 값만 적용됩니다. 예를 들어 `COMPOSE_PROFILES=local-db`와 `COMPOSE_PROFILES=py-ai`가 따로 있으면 `local-db`가 빠져 compose 모델에서 `postgres`가 사라집니다. 프로필은 `COMPOSE_PROFILES=local-db,py-ai`처럼 한 줄로 씁니다.

---

## 5. DB 마이그레이션

- **구성**: Alembic `0001`~`0011`을 SQL로 이식한 `server/migrations/postgres/NNNN_*.sql`과 `server/migrations/sqlite/NNNN_*.sql`을 바이너리에 포함하며, 실행기(`src/db/migrate.rs`)의 `MIGRATIONS` 목록 순서대로 적용합니다.
- **Alembic 호환**: 적용 리비전은 기존과 같은 `alembic_version` 테이블에 기록합니다. FastAPI 서버가 쓰던 DB는 `alembic_version.version_num`의 다음 리비전부터 이어서 적용되므로 **기존 운영 DB를 그대로 연결**할 수 있습니다(빈 DB에 Rust 마이그레이션을 적용한 결과와 Alembic 결과의 `pg_dump -s` 스키마가 동일함을 확인). 알 수 없는 리비전이 기록돼 있으면 기동을 중단합니다.
- **자동 실행**: 서버 기동 시 DB 연결 + 마이그레이션을 **최대 5회(2초 간격) 재시도**한 뒤 서버를 시작합니다. `fridge-server migrate`는 마이그레이션만 수행합니다.
- **SQLite PK 보정**: 레거시 Alembic이 SQLite에 `0005`~`0007` 테이블 PK를 `id BIGINT`로 만들어 자동 증가가 되지 않던 문제를 SQLite용 SQL에서 `INTEGER PRIMARY KEY`로 보정했습니다(PostgreSQL 스키마는 변경 없음).
- **새 마이그레이션 추가 규칙**:
  1. `server/migrations/postgres/NNNN_<name>.sql`과 `server/migrations/sqlite/NNNN_<name>.sql`을 **둘 다** 작성합니다.
  2. `src/db/migrate.rs`의 `MIGRATIONS` 끝에 등록합니다. 리비전 ID는 `alembic_version.version_num`(`VARCHAR(32)`)에 맞게 **32자 이하**로 작성합니다.
  3. `cargo test`(SQLite)와 `TEST_PG_URL=... cargo test`(PostgreSQL)로 양쪽 모두 검증합니다.

---

## 6. OCI Compute VM 배포 구성 (무과금)

`server/Dockerfile`, `server/compose.prod.yml`, `server/Caddyfile`로 구성하며, 테스트·운영 DB는 `.env`만으로 전환합니다.

### 6.1 Docker 이미지
- **멀티스테이지 `server/Dockerfile`**: `rust:1-slim-trixie`에서 의존성 레이어 캐싱 후 릴리스 빌드(`strip`) → `debian:trixie-slim` 런타임(`ca-certificates`, `tzdata`), 비루트 `appuser`, `EXPOSE 8000`, `HEALTHCHECK`는 `fridge-server healthcheck`.
- **1GB VM에서 컴파일하지 않음**: `E2.1.Micro`(1GB RAM)에서 Rust 릴리스 빌드는 불가능에 가까우므로 **GitHub Actions에서 이미지를 빌드**해 VM으로 전송합니다. `compose.prod.yml`의 `api` 서비스는 `image: fridge-server:latest`를 사용하고 `up -d --no-build`로 기동합니다.

### 6.2 VM 초기 준비 (1회)
1. **방화벽 및 포트 개방**: OCI 콘솔 Security List/NSG에서 인바운드 `TCP 80, 443` 허용(`SSH 22`는 본인 IP만), VM OS 방화벽(`firewalld`)에서도 `http`/`https` 개방.
2. **Docker 및 Git 설치** 후 저장소 클론:
   ```bash
   git clone <repo-url> ~/refrigerator_manger
   cd ~/refrigerator_manger/server
   cp .env.example .env
   ```

### 6.3 DB 운용 및 실행
- **운영 DB: PostgreSQL** — `server/.env`에 `COMPOSE_PROFILES=local-db`, `DB_PROVIDER=postgres`를 지정하면 `postgres:16-alpine` 컨테이너가 함께 기동됩니다. Supabase로 옮길 경우 `COMPOSE_PROFILES`를 비우고(워커 사용 시 `py-ai`만 남김) `DB_PROVIDER=supabase` + Pooler URL로 교체합니다.
- **Python AI 워커(선택)**: `COMPOSE_PROFILES`에 `py-ai`를 추가하면(예: `local-db,py-ai`) `ai-worker` 컨테이너가 함께 기동됩니다. 상세는 9절.
- **OOM 우선순위 (Phase 106)**: VM 메모리가 모자랄 때 커널이 Postgres를 먼저 죽이지 않도록 `postgres`는 `oom_score_adj: -900`, 다시 띄우면 되는 `ai-worker`·`ampere-watcher`는 `oom_score_adj: 500`입니다(`api`·`caddy`는 기본값 0). Postgres 메모리 설정은 그대로입니다.
- **기동 명령** (CI가 `fridge-server:latest` 이미지를 적재한 뒤):
  ```bash
  docker compose -f server/compose.prod.yml up -d --no-build --remove-orphans
  ```
  컨테이너가 시작되면 `fridge-server`가 마이그레이션을 자동 적용(최대 5회 재시도)한 뒤 서버를 기동합니다.

### 6.4 무료 DB 자동 중지 방지 Cron
- Supabase Free는 7일 미사용 시 일시정지되므로, VM `crontab -e`에 매일 1회 헬스체크를 등록합니다.
  ```cron
  0 4 * * * curl -fsS http://127.0.0.1:8000/api/v1/health > /dev/null
  ```

### 6.5 운영 전환 전 보안 체크리스트
1. **HTTP → HTTPS 전환**: DuckDNS 등 무료 도메인을 VM 공인 IP에 연결하고 `SITE_ADDRESS`를 `myfridges.duckdns.org`로 지정해 Caddy 자동 TLS를 활성화합니다.
2. **운영 환경 Fail-Fast**: `APP_ENV != "local"`에서 기본/32자 미만 `JWT_SECRET_KEY`, `ALLOW_DEV_LOGIN=true`, 8자 미만 `FAMILY_REGISTRATION_CODE`이면 기동을 차단합니다.
3. **내부 예외 정보 미노출**: `GET /api/v1/health` 실패(`503`) 시 DB 호스트·계정·쿼리 정보는 응답에 넣지 않고 서버 로그에만 기록합니다. API 문서 엔드포인트는 제공하지 않습니다.
   - **Phase 119 로그**: AI 오류의 공급자 원문은 동기·비동기 응답 모두에 싣지 않고 가려서(키 형식 `sk-…`·`AIza…`·`Bearer …`, 500자) 로그에만 남깁니다. AI 작업 로그는 `ai_job{recommendation_id, request_id}` 구간에 묶이고 워커 호출에도 `X-Request-ID`를 실어 워커 로그(`[request_id=…]`)와 맞춰 볼 수 있습니다. 처리기 패닉은 내용까지 로그에 남기고(응답은 일반 500), 중복 키 충돌은 debug로만 남깁니다.
4. **신뢰 프록시 제한 및 Caddy 보안 헤더**: `FORWARDED_ALLOW_IPS`를 Docker 내부 브리지 대역(기본 `172.16.0.0/12`)으로 제한해 `X-Forwarded-For` 위조를 방지하고, `Caddyfile`에 `Strict-Transport-Security`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`와 요청 본문 상한(`1MB`)을 적용합니다.
   - **Phase 97**: Caddy 전역 시간 제한(헤더 읽기 10초·본문 읽기 30초·유휴 2분)과 API 응답 헤더 대기 300초(동기 메뉴 추천 고려)를 둡니다. API 컨테이너는 `stop_grace_period: 30s`이고 서버는 종료 신호 뒤 진행 중 요청을 최대 25초 기다립니다. APK 응답은 gzip 압축에서 제외합니다. Caddyfile은 파일 하나를 바인드 마운트하므로 배포 워크플로가 Caddyfile이 바뀐 배포에서만 정상 기동 확인 뒤 Caddy를 다시 시작합니다. 주기 정리(만료 토큰·초대, 진단·AI 사용 기록 보관, 멈춘 추천 작업)는 운영에서 항상 돌고 `MEDIA_CLEANUP_ENABLED=false`는 사진 정리 두 단계만 끕니다(`MEDIA_CLEANUP_RETENTION_DAYS`는 최소 1일). PostgreSQL 마이그레이션은 advisory lock으로 직렬화하고 회차마다 `lock_timeout` 10초를 둬 기동 재시도로 넘깁니다.
5. **APK 배포**: Phase 22부터 APK는 인증된 `GET /api/v1/releases/android/latest(.apk)`로만 제공하며, `server/releases/`(`.gitignore` 제외)를 `api` 컨테이너에 읽기 전용(`./releases:/app/releases:ro`)으로 마운트합니다.

---

### 6.6 일일 DB 자동 백업 (systemd 타이머)
- 원격 복사(OCI Object Storage)는 6.7을 참고하세요.
- VM(Ubuntu 최소 설치)에는 `cron`이 없으므로 systemd 타이머로 `scripts/backup_db.sh`를 매일 03:30 KST(18:30 UTC)에 실행합니다. 백업은 `~/fridge_backups/fridge_pg_*.sql.gz`(권한 600), 14일 지난 파일은 자동 삭제(Phase 74: 복원 검증에 성공한 백업 옆에 `<파일>.verified` 표시를 남기고, 가장 최근에 검증된 백업 1개는 14일이 지나도 남김), 로그는 `~/fridge_backups/backup.log`. 배포가 마이그레이션을 바꾸면 적용 전에 `fridge_pg_<UTC 시각>_predeploy.sql.gz`도 만듭니다(7절).
- **실패 판정 (Phase 57)**: 아래 경우 종료 코드 1 → `systemctl status fridge-db-backup.service`가 `failed`로 보이고 `backup.log`에 `ERROR`가 남습니다.
  - `server/.env`의 `COMPOSE_PROFILES`에 `local-db`가 있는데 `postgres` 컨테이너가 꺼져 있음(예전에는 "skipping backup"으로 성공 처리됐음). `local-db`가 없고 SQLite 파일도 없는 VM(외부 DB만 사용)은 지금처럼 건너뛰고 0으로 끝납니다.
  - 덤프 실패(`pg_dump` 오류·디스크 부족 등), 원격 복사 실패(6.7), 복원 검증 실패(6.8).
- **시작 제한 시간 (Phase 103)**: 서비스는 `Type=oneshot`이라 기본으로 제한 시간이 없어, `pg_dump`·업로드가 멈추면 서비스가 끝나지 않고 이후 타이머 예약이 모두 건너뛰어졌습니다. `TimeoutStartSec=2h`로 2시간이 지나면 중단(실패)시켜 다음 날 예약이 다시 돕니다. VM의 단위 파일을 갱신하려면 아래 `install`·`daemon-reload`를 다시 실행합니다.
- **임시 파일**: 덤프는 `fridge_*.gz.tmp`에 쓴 뒤 이름을 바꿉니다. 도중에 실패하면 `trap`으로 임시 파일을 지우고, 강제 종료 등으로 남은 하루 넘은 `fridge_*.gz.tmp`는 다음 실행 시작 때 지웁니다.
- **로그 폴더·크기 (Phase 57)**: 서비스의 `ExecStartPre`가 로그 리다이렉트 전에 `~/fridge_backups`를 만들고(첫 실행에서 로그 경로가 없어 실패하던 문제), `backup.log`가 5MB를 넘으면 실행 전에 `backup.log.1`로 넘깁니다(이전 `.1`은 덮어씀, 최대 약 10MB). 지난 기록을 찾을 때는 `backup.log.1`도 함께 봅니다.
- **단위 파일을 바꾼 뒤**: `/etc/systemd/system/`의 복사본은 저장소 갱신으로 바뀌지 않으므로 아래 설치 명령의 `install`·`daemon-reload`를 다시 실행합니다(Phase 57 단위 변경 포함).
- 설치(1회):
  ```bash
  cd ~/refrigerator_manger
  sudo install -m 644 scripts/systemd/fridge-db-backup.service scripts/systemd/fridge-db-backup.timer /etc/systemd/system/
  sudo systemctl daemon-reload && sudo systemctl enable --now fridge-db-backup.timer
  sudo systemctl start fridge-db-backup.service   # 즉시 1회 실행해 확인
  systemctl list-timers fridge-db-backup.timer     # 다음 실행 시각
  ```
- 복원 리허설(운영 DB는 건드리지 않음): `scripts/verify_backup.sh`가 매일 백업 직후 자동으로 수행합니다(6.8). 수동 실행도 같은 스크립트를 씁니다.
- 실제 복원: `docker compose -f server/compose.prod.yml stop api` → 백업을 운영 DB에 적용(백업은 `--clean --if-exists`라 기존 객체를 지우고 다시 만듦) → `up -d api`.

### 6.7 백업 원격 복사 — OCI Object Storage (Phase 40)
6.6의 로컬 백업은 VM 디스크에만 있어 인스턴스 회수·디스크 손상 시 함께 사라집니다. `scripts/backup_db.sh`는 로컬 백업을 만든 뒤 `scripts/upload_backup_oci.sh`로 같은 파일을 OCI Object Storage 버킷에 복사합니다.

- **인증 방식**: 버킷 단위 **쓰기 전용 사전 인증 요청(PAR)** URL 하나만 씁니다. VM에 OCI CLI·SDK·API 키가 필요 없고 `curl`만 씁니다. PAR이 유출돼도 객체를 읽거나 목록을 볼 수 없습니다. 다만 이름을 아는 객체는 같은 이름으로 덮어쓸 수 있어, 설정 워크플로가 버킷의 **객체 버전 관리**를 켜고 이전 버전을 30일 보관합니다(Phase 238 — 콘솔에서 직접 만든 버킷은 버전 관리를 직접 켜야 함). 업로드 시 `Content-MD5`를 보내 Object Storage가 내용을 검증하고, 실패하면 최대 4회 재시도합니다. 로그에는 PAR 토큰을 남기지 않습니다.
  - **Phase 103**: PAR URL은 curl 인자가 아니라 표준 입력의 curl 설정(`curl -K -`, `url = "…"`)으로 넘겨 같은 VM의 `ps`에 보이지 않습니다. curl 오류 메시지는 버리지 않고 `curl error (attempt N): …`로 기록하되 토큰은 `/p/***/`로 가립니다.
- **동작**: PAR이 설정되지 않았으면 원격 복사만 건너뛰고 종료 코드 0. 업로드가 끝내 실패하면 로컬 백업은 그대로 두고 종료 코드 1 → `systemctl status fridge-db-backup.service`가 `failed`로 보입니다.
- **비용**: Always Free Object Storage 20GB 안에서 동작합니다. 백업 1개는 수 MB(gzip) 수준이라 90일 보관해도 1GB 미만입니다.

**자동 설정 (권장) — GitHub Actions `Set up OCI Object Storage DB Backup`**
VM에 ampere-watcher의 OCI API 키·설정(`server/ampere-watcher/config/config.toml`, `oci_api_key.pem`)이 있으면 콘솔 작업 없이 버튼 한 번으로 끝납니다.
1. GitHub → Actions → `Set up OCI Object Storage DB Backup` → `Run workflow` (기본값: 새 PAR은 기존 PAR 파일이 없을 때만 발급, 보관 90일)
2. 워크플로가 SSH(배포용 `OCI_SSH_KEY`)로 VM에 접속해 다음을 수행합니다.
   - 백업 스크립트 3개만 `main` 기준으로 갱신
   - ampere-watcher 이미지(python + oci SDK) 안에서 `scripts/oci_backup_setup.py` 실행: 버킷 `fridge-db-backups`(Private, Standard, 테넌시 루트 구획) 생성 또는 확인 → 수명 주기 규칙(`db/` N일 삭제) → **쓰기 전용 PAR**(1년) 발급 → 백업 서비스 사용자 홈의 `~/.config/fridge/oci_backup_par_url`(600)에 저장 → 같은 이름의 이전 PAR 삭제
   - `fridge-db-backup.service` 1회 실행 후 이번 실행 로그에 `Uploaded to OCI Object Storage`가 없으면 실패
3. ampere-watcher `config.toml`은 **읽기만** 합니다. `fingerprint` 값이 틀려 있어도 개인 키에서 지문을 다시 계산해 씁니다(파일은 고치지 않음). 해당 API 키가 OCI 콘솔 `내 프로필 → API 키`에 등록돼 있어야 하며, 등록돼 있지 않으면 `NotAuthenticated`(401)로 실패합니다 → 아래 수동 설정으로 진행합니다.
4. 수명 주기 규칙이 권한 오류로 실패하면 경고만 남기고 계속합니다(업로드에는 영향 없음). 정책 추가 후 다시 실행하면 됩니다.
   - **Phase 103**: 수명 주기 정책은 버킷 규칙 전체를 바꾸는 API라, 기존 정책을 먼저 읽어(`404`면 정책 없음) 다른 규칙은 그대로 두고 이름이 `delete-old-db-backups`인 규칙만 교체(없으면 추가)합니다. 기존 정책을 읽지 못하면(권한 등) 다른 규칙을 지우지 않도록 쓰지 않고 경고만 남깁니다.
   - **Phase 103**: Secret으로 올린 PAR 임시 파일(`/tmp/fridge_oci_par_url`)은 원격 스크립트 시작에 건 `trap … EXIT`로 중간에 끝나도 지웁니다.
5. **PAR 만료 전 교체**: 워크플로를 `force_new_par = true`로 다시 실행합니다(새 PAR 저장 후 이전 PAR 삭제). 로그에 만료일(`만료 YYYY-MM-DD`)이 찍힙니다.
6. 버킷 리전은 ampere-watcher 설정의 `region`입니다(VM 리전과 달라도 동작하며, 다른 리전이면 재해 대비에 오히려 유리).

**VM에 OCI API 키가 없을 때 — 콘솔 PAR + GitHub Secret (VM 접속 불필요)**
2026-12-14 운영 VM에는 ampere-watcher `config.toml`만 있고 개인 키 `oci_api_key.pem`이 없어 위 자동 설정이 OCI 호출 전에 멈췄습니다. 이 경우:
1. 아래 `수동 설정 (OCI 콘솔)` 1~3단계로 버킷·쓰기 전용 PAR·수명 주기 규칙을 만듭니다.
2. GitHub → 저장소 `Settings → Secrets and variables → Actions → New repository secret` — 이름 `OCI_BACKUP_PAR_URL`, 값은 PAR URL(끝이 `/o/`).
3. 같은 워크플로를 다시 실행합니다. Secret이 있으면 OCI API 단계를 건너뛰고 PAR을 VM에 저장(600)한 뒤 백업 1회 실행·업로드 확인까지 합니다. PAR 교체 시에는 Secret 값을 바꾸고 다시 실행합니다.

**수동 설정 (OCI 콘솔) — 자동 설정을 못 쓸 때**
1. **버킷 생성**: `스토리지 → 오브젝트 스토리지 → 버킷 → 버킷 생성` — 이름 `fridge-db-backups`, 기본 스토리지 계층 `표준`, 가시성 `전용(Private)`. 버킷은 VM과 같은 리전에 만듭니다.
2. **쓰기 전용 PAR 생성**: 버킷 → `사전 인증된 요청 → 사전 인증된 요청 생성`
   - 대상: `버킷`, 액세스 유형: **`객체 쓰기 허용`**(읽기·목록 허용 끄기)
   - 만료: 1년 뒤 등 먼 날짜. **만료일을 캘린더에 기록**하고, 만료 전에 새 PAR로 교체합니다.
   - 생성 직후 한 번만 보이는 URL(`https://objectstorage.<리전>.oraclecloud.com/p/<토큰>/n/<네임스페이스>/b/fridge-db-backups/o/`)을 복사합니다.
3. **(권장) 보관 기간 규칙**: 버킷 → `수명 주기 정책 규칙 → 규칙 생성` — 대상 접두사 `db/`, 동작 `삭제`, `90`일. 규칙 생성이 권한 오류로 막히면 테넌시 루트 구획에 정책 `Allow service objectstorage-<리전 식별자> to manage object-family in tenancy`을 추가한 뒤 다시 만듭니다. 규칙 없이 두면 백업이 계속 쌓이므로 가끔 콘솔에서 오래된 객체를 지웁니다.

**수동 설정 (VM)**
```bash
cd ~/refrigerator_manger && git pull --ff-only    # 서버 배포 시에도 자동 동기화됨
install -d -m 700 ~/.config/fridge
( umask 077; read -r -s -p "PAR URL: " U && printf '%s\n' "$U" > ~/.config/fridge/oci_backup_par_url ); echo
sudo systemctl start fridge-db-backup.service      # 즉시 1회 실행
tail -n 5 ~/fridge_backups/backup.log              # "Uploaded to OCI Object Storage: db/fridge_pg_….sql.gz" 확인
```
콘솔의 버킷 `객체` 목록에 `db/fridge_pg_<UTC 시각>.sql.gz`가 생겼는지도 확인합니다. PAR URL은 저장소나 `server/.env`에 넣지 않습니다.

**복원 (원격 백업에서)**: 쓰기 전용 PAR로는 내려받을 수 없으므로 OCI 콘솔에서 객체를 다운로드(또는 그 객체에만 짧은 만료의 읽기 PAR을 만들어 `curl -o`)한 뒤 6.6의 복원 절차를 따릅니다.

**점검**
- `systemctl list-timers fridge-db-backup.timer` — 다음 실행 시각
- `grep "Backup verified" ~/fridge_backups/backup.log | tail -n 3` — 최근 복원 검증 결과(6.8), `grep "VERIFY FAILED" ~/fridge_backups/backup.log` — 검증 실패 기록
- `grep -c "Uploaded to OCI" ~/fridge_backups/backup.log` — 누적 업로드 횟수, `grep ERROR ~/fridge_backups/backup.log` — 실패 기록
- PAR 교체: 새 PAR을 만들어 위 `read` 명령으로 파일을 덮어쓴 뒤 기존 PAR 삭제

### 6.8 백업 복원 자동 검증 (Phase 45)
백업 파일이 만들어졌다는 것만으로는 복원이 되는지 알 수 없습니다. `scripts/backup_db.sh`는 PostgreSQL 백업을 만든 뒤(원격 복사 성공 여부와 무관하게) `scripts/verify_backup.sh`로 그 파일을 실제로 복원해 봅니다.

| 단계 | 내용 | 실패 시 |
| --- | --- | --- |
| 1 | 파일 존재·크기·`gzip -t` 무결성 확인 | 종료 코드 1 |
| 2 | 임시 DB `fridge_verify_<시각>_<PID>` 생성 후 백업 전체 복원(`ON_ERROR_STOP`) | 종료 코드 1, 첫 오류 한 줄 기록 |
| 3 | 필수 테이블(`users`·`households`·`items`, `REQUIRED_TABLES`로 변경 가능) 존재 확인. 운영 DB에는 행이 있는데 백업에서 0행이면 실패 | 종료 코드 1 |
| 4 | 임시 DB 삭제(성공·실패 모두) | 경고 기록 |

- 운영 DB는 행 수 조회(읽기)만 합니다. 행 수가 운영과 정확히 같은지는 비교하지 않습니다(백업 이후 변경분 때문).
- 성공 로그: `Backup verified by restore: fridge_pg_….sql.gz (N tables, M rows; users=… households=… items=…)`. 실패 로그: `VERIFY FAILED: …` — 둘 다 `~/fridge_backups/backup.log`.
- 검증이 실패하면 `fridge-db-backup.service`가 실패 상태가 됩니다(`systemctl status fridge-db-backup.service`). 백업 파일과 원격 복사본은 지우지 않습니다.
- 별도 설치는 없습니다. VM의 저장소가 갱신되면 다음 03:30 KST 실행부터 적용됩니다. 끄려면 서비스 환경에 `VERIFY_BACKUP=0`.
- 수동 실행: `scripts/verify_backup.sh`(최신 백업) 또는 `scripts/verify_backup.sh ~/fridge_backups/fridge_pg_….sql.gz`. 백업이 없으면 건너뜁니다(종료 코드 3). PostgreSQL 컨테이너가 꺼져 있으면 `COMPOSE_PROFILES`에 `local-db`가 있을 때는 실패(`VERIFY FAILED`, 종료 코드 1), 없을 때만 건너뜁니다(종료 코드 3, Phase 57).
- **종료 코드 (Phase 103)**: `0` 검증 성공, `1` 검증 실패, `3` 검증하지 않고 건너뜀. 예전에는 건너뛰어도 0이라 `backup_db.sh`가 검증하지 않은 백업에 `.verified`를 남겼습니다. 이제 `backup_db.sh`는 0일 때만 `.verified`를 만들고, 3이면 `Restore verification skipped; … is not marked as verified.`를 기록한 뒤 백업은 실패로 보지 않습니다(그 밖의 코드는 지금처럼 실패). 배포 전 백업(`deploy-server.yml`)은 `VERIFY_BACKUP=0`이라 검증을 부르지 않아 영향이 없습니다.
- 디스크: 임시 DB가 운영 DB와 비슷한 크기를 잠시 차지합니다.
- 테스트: `scripts/tests/test_verify_backup.py` — 임시 PostgreSQL 서버에서 정상·손상 파일·SQL 오류·테이블 누락·빈 테이블·백업 없음 8개 경우 확인. `scripts/tests/test_backup_db.py`(Phase 57) — 가짜 `docker`로 `backup_db.sh` 실패 경로(덤프 도중 실패, `postgres` 꺼짐, 임시 파일 정리)와 `verify_backup.sh`의 `postgres` 꺼짐 처리 10개 경우 확인.

### 6.9 비밀번호 재설정 명령 (Phase 154)
가족이 비밀번호를 잊었거나 잘못 입력해 계정이 잠겼을 때, 앱에는 되찾는 방법이 없고 가입은 상한(`MAX_REGISTERED_USERS`, 기본 2명)이 있어 새로 만들 수도 없습니다. 서버 관리자가 VM에서 실행 중인 `api` 컨테이너 안의 같은 실행 파일로 비밀번호를 바꿉니다.

```bash
# 새 비밀번호를 표준 입력 한 줄로 넣는다(-T: 터미널 없이 표준 입력 전달). 셸 기록에 남기지 않으려면 read -s 사용
read -rs NEW_PW && printf '%s\n' "$NEW_PW" | \
  docker compose -f server/compose.prod.yml exec -T api /app/fridge-server reset-password mom; unset NEW_PW
```

- **아이디**: 로그인과 같이 앞뒤 공백을 떼고 소문자로 찾습니다. 아이디·비밀번호 계정이 아니거나 없으면 `해당 아이디의 계정이 없습니다.`와 함께 0이 아닌 종료 코드.
- **새 비밀번호**: 표준 입력 첫 줄(끝의 줄바꿈만 뗌). 가입과 같은 규칙 — 8~128자, 공백만은 안 됨, NUL 문자 안 됨. 어기면 이유를 출력하고 0이 아닌 종료 코드(아무것도 바꾸지 않음).
- **하는 일**: 가입·로그인과 같은 scrypt 해시로 저장, 로그인 실패 횟수·잠금(`failed_login_attempts`·`locked_until`) 해제, 그 사용자의 살아 있는 리프레시 토큰 모두 폐기(다른 기기는 다시 로그인; Phase 157: 비밀번호 변경과 같은 `replaced_by_id = -1` 표시라 옛 기기가 나중에 갱신해도 재설정 뒤 로그인한 기기는 끊기지 않음). 성공하면 `비밀번호를 바꿨습니다: mom (사용자 id 1), 잠금 해제, 로그인 세션 N개 종료`.
- 명령도 서버 시작과 같이 DB 연결·마이그레이션을 먼저 합니다(같은 `.env`). 운영 보안 설정 검사(`validate_production_security`)도 같습니다.

### 6.10 계정 목록·삭제 명령 (Phase 173)
가입 상한(`MAX_REGISTERED_USERS`)이 찼거나 안 쓰는 계정을 정리할 때 씁니다. SQL을 직접 실행하지 않습니다.

```bash
docker compose -f server/compose.prod.yml exec -T api /app/fridge-server list-users
```

```bash
# 미리보기: 무엇이 바뀌는지만 보여 주고 아무것도 바꾸지 않음
docker compose -f server/compose.prod.yml exec -T api /app/fridge-server delete-user old_id --give-to keep_id
```

```bash
# 실제 삭제 (먼저 6.6절 DB 백업)
docker compose -f server/compose.prod.yml exec -T api /app/fridge-server delete-user old_id --give-to keep_id --yes
```

- **기록**: 지울 계정이 등록·수정한 품목·장보기·활동·추천 기록은 넘겨받을 계정이 한 것으로 바뀝니다(되돌릴 수 없음).
- **가구**: 혼자 쓰던 가구는 넘겨받을 계정이 방장이 되어 데이터가 남습니다. 함께 쓰던 가구에 방장이 없어지면 넘겨받을 계정(구성원일 때)이나 가장 오래된 구성원이 방장이 됩니다. 지울 계정이 속한 가구의 초대 코드는 모두 지워지므로 필요하면 새로 만듭니다.
- **세션**: 지운 계정으로 로그인한 기기는 바로 로그아웃됩니다. 중간에 실패하면 아무것도 바뀌지 않습니다.

### 6.11 운영 설정 점검 명령 (Phase 179)
```bash
docker compose -f server/compose.prod.yml exec -T api /app/fridge-server check-config
```

- 실행 중인 `api` 컨테이너의 설정을 점검합니다. `.env`를 고쳤다면 `docker compose -f server/compose.prod.yml up -d api`로 다시 띄운 뒤 실행합니다.
- `[고칠 것]`이 없으면 `고칠 보안 설정이 없습니다.`가 나옵니다. 비밀번호·키·등록코드 값은 출력하지 않습니다.

### 6.12 Caddy·PostgreSQL 이미지 갱신 (Phase 180)
- **Caddy**: 서버를 배포할 때마다 `scripts/update_caddy.sh`가 자동으로 갱신하고, API가 응답하지 않으면 이전 이미지로 되돌립니다.
- **PostgreSQL**: 자동으로 갱신하지 않습니다. 가끔 백업한 뒤 직접 갱신합니다(같은 16 버전 안의 수정, 1분 안팎 중단).

```bash
bash scripts/backup_db.sh && docker compose -f server/compose.prod.yml pull postgres && docker compose -f server/compose.prod.yml up -d --no-build postgres
```

### 6.13 백업 매일 확인 (Phase 182)
`Backup Check (daily)` 워크플로가 매일 05:17 KST에 VM의 백업을 확인합니다(아무것도 바꾸지 않음). Actions 탭에서 수동으로도 실행할 수 있습니다.

- **실패하면** GitHub가 메일로 알립니다. 실행 기록의 `PROBLEM:` 줄에 이유가 있습니다(타이머 꺼짐, 최근 백업 없음·25시간 넘음·손상, 복원 검증 4일 넘게 없음, 디스크 300MB 미만, 지난 백업 실행 실패, VM 밖 업로드 25시간 넘게 없음).
- **VM 밖 복사를 설정하지 않았으면** 월요일과 수동 실행에서 실패합니다. 6.7절대로 설정하면 사라집니다.
- VM에서 직접 볼 때: `bash scripts/check_backup.sh`

### 6.17 예전 기록의 위치 좌표 지우기 (Phase 258)
Phase 257 이전에는 앱이 좌표를 보낸 추천의 지역 표시에 `(GPS 위도, 경도)` 가 붙어 추천 결과·활동 기록에 저장됐습니다. 지금은 위치·동네·가격 정보를 저장하지 않고(Phase 258–264), 예전 기록도 API 응답에는 빈 값·상수로 나갑니다. 이 명령은 DB 에 남은 값까지 지웁니다 — 좌표 이름표, 가구의 동네·단골 마트(`households.region_name`·`preferred_marts` → `NULL`), 추천 결과의 지역(`resolved_region` → `대한민국`)·가격 후보(`[]`)·예상 비용(`null`)·`route.price_lookup`, 저장된 요청 조건의 `latitude`·`longitude`·`region_override`(→ `null`). **Phase 264부터 배포 워크플로(`deploy-server.yml`)가 상태 확인 뒤 자동으로 실행합니다**(미리보기에서 바꿀 것이 있으면 `_prescrub` 백업 후 `--apply`, 실패하면 경고만 남기고 다음 배포 때 다시 시도). 직접 실행하려면:

```bash
# 1) 미리보기 — 아무것도 바꾸지 않고 몇 행이 바뀔지 보여 줍니다(좌표 숫자는 # 로 가림)
docker compose -f server/compose.prod.yml exec -T api /app/fridge-server scrub-location-data
# 2) 백업
BACKUP_TAG=_prescrub bash scripts/backup_db.sh
# 3) 적용
docker compose -f server/compose.prod.yml exec -T api /app/fridge-server scrub-location-data --apply
```

다시 실행하면 0건이 나옵니다. 처리 중인 추천은 건너뜁니다.

### 6.16 AI 추천 실행 기록 보기 (Phase 242·244)
`추천이 이상했어`라는 말을 들었을 때, 그 추천이 어느 경로로 만들어졌고 어디서 얼마나 걸렸는지 봅니다. 기록에는 숫자와 코드만 있습니다(품목·메뉴 이름 없음).

```bash
python scripts/fetch_menu_traces.py                # 최근 20건
python scripts/fetch_menu_traces.py --failed-only  # 실패·오류만
python scripts/fetch_menu_traces.py --id 123       # 한 건 상세(단계별 시간)
python scripts/fetch_menu_traces.py --limit 50 --summary  # 최근 50건 요약(목록 요리 비율, 대체·다시 생성 횟수)
```

키는 진단 수신함과 같습니다(`FRIDGE_INBOX_KEY` 또는 `diagnostics_local/.env.local`). Phase 242 배포 이전의 추천은 `기록 없음`으로 나옵니다.

### 6.15 서비스 상태 매일 확인 (Phase 233)
`Backup Check (daily)` 워크플로가 백업 확인에 이어 `scripts/check_health.sh` 로 서비스 상태를 확인합니다(읽기만 함).

- 확인: `api`·`caddy`(로컬 DB 를 쓰면 `postgres`) 컨테이너, Caddy 를 거친 API 응답, 인증서 남은 날(14일 이하면 문제), 루트 디스크 여유(기본 2GB — `MIN_FREE_MB`).
- 문제가 있으면 그날 실행이 실패해 GitHub 가 메일로 알립니다. 실행 기록의 `PROBLEM:` 줄에 이유가 있습니다.
- VM 에서 직접: `bash scripts/check_health.sh`

### 6.14 올린 사진 백업·복원 (Phase 207)
매일 DB 백업 뒤에 `scripts/backup_media.sh`가 올린 품목 사진(`media_data` 볼륨)을 `~/fridge_backups/media_<UTC 시각>.tar.gz`로 묶습니다.

- 사진이 지난번과 같으면 새로 만들지 않습니다. 로컬에는 최근 2개만 남깁니다(`MEDIA_KEEP`).
- 사진이 그대로여도 7일이 지나면 다시 만들어 올립니다(`MEDIA_REFRESH_DAYS`). 버킷의 `media/` 는 30일 뒤 지워지므로(6.7 설정 워크플로가 규칙을 넣음) 최신 묶음이 항상 남습니다.
- VM 밖 복사(6.7)를 설정했으면 버킷의 `media/` 아래에도 올립니다. 설정하지 않았으면 VM 안에만 있으므로 VM을 잃으면 사진도 잃습니다.
- 끄려면 서비스 환경에 `MEDIA_BACKUP=0`. 배포 전 백업에서는 돌지 않습니다.
- **복원** (DB를 복원한 뒤, api 컨테이너가 떠 있는 상태에서):
  ```bash
  cd ~/refrigerator_manger
  docker compose -f server/compose.prod.yml exec -T api tar -xzf - -C /app/data/media < ~/fridge_backups/media_<UTC 시각>.tar.gz
  ```
  묶음에 없는 사진을 가리키는 DB 행은 앱에서 사진 없이 보입니다.

## 7. 코드 수정 시 자동 검증·배포 (GitHub Actions CI/CD)

`.github/workflows/deploy-server.yml`은 `server/**`, `legacy/fastapi-server/**`(Phase 26 AI 워커) 또는 워크플로 파일 변경 시 동작합니다.

1. **GitHub Repository Secrets**: `OCI_HOST`, `OCI_USER`(예: `opc`), `OCI_SSH_KEY`, 선택 `OCI_SSH_KNOWN_HOSTS`, 선택 `OCI_APP_DIR`(기본 `$HOME/refrigerator_manger`). `$HOME/...`·`~/...` 형태로 넣어도 서버·APK 배포 모두 VM 홈 기준 절대경로로 해석됩니다(Phase 34 이전 APK 배포는 `~/'$HOME'/...`에 잘못 배포됨).
2. **`test` Job (PR 및 `main` push)**: `cargo fmt --all -- --check` → `cargo clippy --all-targets --locked -- -D warnings` → `cargo test --locked`(SQLite) → PostgreSQL 16 서비스 컨테이너로 `TEST_PG_URL`/`TEST_DATABASE_URL` 지정 후 `cargo test --locked`.
3. **`worker-test` Job (PR 및 `main` push, `test`와 병렬)**: `legacy/fastapi-server`에서 `uv sync --frozen --extra dev` → `uv run ruff check .` → AI 워커 테스트(`tests/**/test_*worker*.py`, 없으면 실패) `pytest -q`.
4. **`deploy` Job (`main` push / 수동 실행만, `test`·`worker-test` 통과 후)**:
   - **동시 실행 방지 (Phase 57)**: `deploy` Job은 `setup-oci-backup.yml`과 같은 `concurrency` 그룹 `oci-vm-ops`(진행 중 취소 없음)에 속해, 같은 VM 체크아웃을 두 워크플로가 동시에 건드리지 않습니다. GitHub는 그룹당 대기 실행을 하나만 두므로, 하나가 도는 동안 두 개가 더 대기하면 먼저 대기하던 쪽이 취소됩니다 → 취소된 워크플로는 끝난 뒤 다시 실행합니다.
   1. SSH로 VM의 `uname -m`을 확인해 `linux/amd64` 또는 `linux/arm64` 결정(arm64면 QEMU 설정)
   2. SSH로 VM `server/.env`의 `COMPOSE_PROFILES`에 `py-ai`가 있는지 판별(`PY_AI=true|false`)
   3. Docker Buildx로 `server/` 이미지 빌드(`fridge-server:latest`, `fridge-server:<sha>`, GHA 캐시). `PY_AI=true`이면 `legacy/fastapi-server/Dockerfile.worker` 이미지도 빌드(`fridge-ai-worker:latest`, `fridge-ai-worker:<sha>`, GHA 캐시 scope `ai-worker`)
   4. (Phase 106) SSH로 VM 디스크 여유 공간 확인: Docker 루트(`docker info --format '{{.DockerRootDir}}'`, 읽지 못하면 `/var/lib/docker`, 그것도 없으면 `/`)와 `/tmp`가 각각 **2048MB 이상**이어야 합니다. 모자라면 `Not enough disk space on the VM: …`을 남기고 업로드·`git reset` 전에(되돌릴 것 없이) 실패로 끝납니다 → VM에서 `docker image prune -f`·`docker builder prune -f`·`/tmp` 정리 후 다시 실행합니다.
   5. `docker save | gzip` → `scp`로 VM `/tmp` 전송 → VM에서 `docker load` (워커 이미지는 `PY_AI=true`일 때만)
   6. VM에서 바꾸기 전 상태(현재 커밋, 실행 중인 `api` 이미지 → `fridge-server:previous`, 워커 이미지 → `fridge-ai-worker:previous`)를 기록 → `git fetch` + `git reset --hard <워크플로 커밋 GITHUB_SHA>`(Phase 57: 이미지 `<sha>` 태그와 같은 커밋의 `compose.prod.yml`·`Caddyfile`을 씀. 예전에는 `origin/main`이라 사이에 다른 커밋이 들어오면 어긋날 수 있었음, `legacy/` 포함 저장소 전체 동기화) → `PY_AI=false`이면 남아 있는 `ai-worker` 컨테이너 제거 → `ampere-watcher` 빌드(Phase 106: 실패해도 `::warning::`만 남기고 계속 — 빌드가 실패하면 이미지 태그가 그대로라 이전 감시기 이미지로 뜨고, 이전 이미지도 없으면 이번 배포의 `up -d`에 `--scale ampere-watcher=0`을 붙여 감시기만 띄우지 않음) → 미디어 볼륨 소유권 보정(`docker compose run -T ... </dev/null`) → (Phase 74) 이번 배포가 `server/migrations`를 바꾸면 `BACKUP_TAG=_predeploy UPLOAD_BACKUP=0 VERIFY_BACKUP=0 scripts/backup_db.sh`로 즉시 백업(로컬 DB가 없으면 건너뜀, 실패하면 배포 중단·되돌리기) → `docker compose -f server/compose.prod.yml up -d --no-build --remove-orphans`
      - **주의 (Phase 34)**: 원격 스크립트는 `ssh ... bash -s <<EOF`로 stdin을 통해 전달됩니다. 그 안의 `docker compose run`/`exec` 등 stdin을 읽는 명령은 반드시 `-T`와 `</dev/null`로 분리해야 합니다. 그렇지 않으면 남은 스크립트를 삼켜 `up -d`·헬스체크 없이 **exit 0(성공)**으로 끝납니다(Phase 25~33 배포가 실제 미적용된 원인).
   7. `/api/v1/health` 최대 20회(3초 간격) 확인 후, 실행 중인 `api` 컨테이너 이미지 ID가 방금 로드한 `fridge-server:latest`와 같은지 대조(다르면 실패, Phase 34). 실패 시 `api` 로그 출력 후 아래 8의 되돌리기를 거쳐 실패 처리. `PY_AI=true`이면 `ai-worker` 헬스 상태를 최대 60초 확인하되, 비정상이어도 **경고만** 남기고 배포는 성공 처리(`api`가 `fast`로 폴백)
   8. **실패 시 되돌리기 (Phase 57)**: 커밋 전환 이후 어떤 이유로든(헬스체크 실패·이미지 불일치·명령 실패) 0이 아닌 코드로 끝나면 직전 커밋으로 `git reset --hard`, `fridge-server:previous`를 `latest`로 다시 태그(`PY_AI=true`이고 이전 워커 이미지가 있으면 워커도) → `up -d --no-build --remove-orphans` → 헬스체크 최대 20회. 되돌리기에 성공해도 워크플로는 **실패(빨간색)**로 끝나므로 원인을 고쳐 다시 배포합니다. 헬스체크 통과 뒤의 워커 확인·이미지 정리 실패로는 되돌리지 않습니다. 마이그레이션 리비전이 바뀌었거나, (Phase 74) 외부 DB(Supabase 등)라 리비전을 읽을 수 없는데 이번 배포가 `server/migrations`를 바꿨으면 이전 바이너리가 기동하지 못하므로 되돌리지 않고 새 버전을 둡니다.
      - **되돌리지 못하는 경우**: 첫 배포라 이전 이미지가 없을 때, 새 버전이 DB 마이그레이션을 이미 적용했을 때(이전 바이너리는 알 수 없는 `alembic_version` 리비전이 있으면 기동을 멈춤, 5절). 로컬 PostgreSQL이면 전환 전·후 리비전을 비교해 바뀌었으면 이전 이미지로 바꾸지 않고 새 버전을 그대로 둔 채(늦게라도 뜰 수 있음) `DB migration moved … the new version is left running`을 남기고 실패로 끝납니다. 이 경우나 `Rollback did not pass the healthcheck either`가 남은 경우에는 원인을 고친 새 커밋을 배포하거나 `docker tag fridge-server:<sha> fridge-server:latest`로 고른 이미지를 직접 올립니다. 이미지 정리 시 `latest`·`previous`와 최근 `<sha>` 3개는 남깁니다.
      - 되돌리기 경로는 가짜 `git`·`docker`·`curl`로 흐름만 확인했고 실제 VM에서 실패를 겪어 본 적은 없습니다(로드맵 Phase 57 운영 확인 항목).
   - 프로필이 꺼진 기본 배포 경로는 Phase 25와 동일하며, 판별용 SSH 1회만 추가됩니다.

---

## 8. 롤백 절차 (FastAPI 서버로 되돌리기)

DB 스키마는 Phase 25 전후로 동일하고(`alembic_version` 리비전 체인 공유), 환경 변수도 호환되므로 FastAPI 서버로 안전하게 되돌릴 수 있습니다. 롤백 시에도 현재 PostgreSQL `.env`를 그대로 사용합니다.

1. VM에 SSH 접속 후 Phase 25 직전 커밋으로 이동합니다.
   ```bash
   cd ~/refrigerator_manger
   PREV=$(git log --format=%H --diff-filter=A -- server/Cargo.toml | tail -1)^   # Rust 서버 추가 직전 커밋
   git checkout "$PREV"
   ```
2. 이전 `compose.prod.yml`은 `server/Dockerfile`(Python)로 `api` 이미지를 빌드하므로, VM에서 다시 빌드해 기동합니다.
   ```bash
   C="docker compose -f server/compose.prod.yml"
   $C build api ampere-watcher
   $C run --rm --no-deps --user root --entrypoint sh api -c "mkdir -p /app/data/media && chown -R appuser:appuser /app/data/media"
   $C up -d --remove-orphans
   curl -fsS http://127.0.0.1:8000/api/v1/health
   ```
3. 다음 `main` push 시 CI가 Rust 서버를 다시 배포하므로, 롤백을 유지하려면 `main`에서 Phase 25 변경을 revert하거나 `deploy-server.yml` 실행을 일시 중지합니다.
4. 원인 수정 후 VM에서 `git checkout main`으로 되돌리고 CI 재배포(`workflow_dispatch`)를 실행합니다.

---

## 9. Python AI 워커 (Phase 26, `deepagents` 위임)

Rust로 포팅하지 않은 `LangGraph` + `DeepAgents` 파이프라인을 `legacy/fastapi-server/app/worker.py`(FastAPI)가 실행합니다. 계약(경로·헤더·JSON 필드)의 단일 기준은 [AI 메뉴 추천 명세 2.6절](../03-features/05-ai-menu-recommendation.md)입니다.

### 9.1 활성 조건과 환경 변수
- `AI_MENU_MODE=live` + `AI_MENU_PIPELINE=deepagents` + `PY_AI_WORKER_URL` 설정 시에만 Rust가 워커를 호출합니다. 하나라도 빠지면 기존 `fast` 파이프라인으로 실행됩니다.
- 워커 설정은 Rust 서버와 **같은 `server/.env`**에 적습니다(`OPENAI_API_KEY`, `GEMINI_API_KEY`, 모델·버킷 한도, `AI_MENU_TIMEOUT_SECONDS`, `AI_MENU_RECURSION_LIMIT`, `PY_AI_WORKER_TOKEN` 등). DB 관련 값은 사용하지 않으며 Alembic도 실행하지 않습니다.
- **(Phase 106) 워커 컨테이너에는 워커가 읽는 값만 들어갑니다.** `compose.prod.yml`의 `ai-worker`는 `env_file: .env` 대신 `environment:`에 워커 코드(`app.worker`가 불러오는 모듈)가 읽는 `Settings` 필드 40개(Phase 148 `AI_DECISION_MODE`·Phase 257 `AI_CATALOG_CHOICE_ENABLED`·`AI_CATALOG_PARTIAL_FILL_ENABLED` 추가, Phase 264 `DAISO_MCP_*` 3개 제거)를 `KEY: "${KEY-기본값}"`으로 나열합니다. Compose가 같은 `server/.env`로 보간하므로 `.env` 작성법은 그대로이고, `-`(콜론 없음)라서 `.env`에 빈 값으로 적은 키는 빈 값 그대로, 없는 키만 기본값(워커 `Settings` 기본값과 같음)이 들어가 예전 `env_file`과 동작이 같습니다. `JWT_SECRET_KEY`·`DATABASE_URL`·`FAMILY_REGISTRATION_CODE`·`INBOX_READ_KEY` 등은 워커에 들어가지 않습니다(워커 기동에도 필요 없음).
  - 넘기는 키: `APP_ENV`, `PY_AI_WORKER_TOKEN`·`PY_AI_WORKER_MAX_CONCURRENCY`·`PY_AI_WORKER_MAX_BODY_BYTES`, `OPENAI_API_KEY`·`OPENAI_MODEL`·`OPENAI_FALLBACK_MODELS`·`OPENAI_BULK_MODEL`·`OPENAI_BULK_DAILY_TOKEN_LIMIT`·`OPENAI_PREMIUM_MODEL`·`OPENAI_PREMIUM_DAILY_TOKEN_LIMIT`·`OPENAI_QUOTA_RESET_TIMEZONE`, `GEMINI_API_KEY`·`GEMINI_MODEL`·`GEMINI_FALLBACK_MODELS`·`GEMINI_DAILY_TOKEN_LIMIT`·`GEMINI_DAILY_REQUEST_LIMIT`·`GEMINI_DAILY_SEARCH_LIMIT`·`GEMINI_QUOTA_RESET_TIMEZONE`·`GEMINI_TIMEOUT_SECONDS`·`GEMINI_THINKING_BUDGET`, `AI_MENU_MODE`·`AI_MENU_PIPELINE`·`AI_MENU_TIMEOUT_SECONDS`·`AI_MENU_RECURSION_LIMIT`·`AI_MENU_MAX_INVENTORY_ITEMS`·`AI_MENU_YOUTUBE_VERIFY_ENABLED`·`AI_MENU_ESTIMATED_TOKENS_PER_RUN`, `AI_ROUTING_STRATEGY`·`AI_STRICT_FREE_TIER_GUARD`·`AI_QUOTA_SAFETY_MARGIN_PERCENT`·`AI_QUOTA_LOW_PERCENT`·`AI_PREMIUM_MIN_REMAINING_TOKENS`·`AI_MAX_OUTPUT_TOKENS_PER_CALL`·`AI_USAGE_LOG_RETENTION_DAYS`·`AI_DECISION_MODE`(Phase 148, 기본 `rules` — `model`이면 결정 노드가 애매할 때만 가장 싼 버킷 모델에 실행 등급을 물음, 사용량 `task_role=DECISION`, [AI 추천 2.11절](../03-features/05-ai-menu-recommendation.md#211-langgraph-결정-노드로-비용-최적화-python-워커-phase-148)), `AI_CATALOG_CHOICE_ENABLED`·`AI_CATALOG_PARTIAL_FILL_ENABLED`(Phase 257, 기본 `true` — 추천 응답 형식의 후보 선택 칸 `catalog_title`, [AI 추천 2.14절](../03-features/05-ai-menu-recommendation.md)), `YOUTUBE_API_KEY`·`YOUTUBE_TIMEOUT_SECONDS`. **제거된 변수(Phase 264)**: `DAISO_MCP_ENABLED`·`DAISO_MCP_BASE_URL`·`DAISO_MCP_TIMEOUT_SECONDS`(워커·서버)와 `AI_PRICE_SEARCH_RESERVE`(서버)는 더 읽지 않습니다 — `.env`에 남아 있어도 무시되므로 지워도 됩니다.
  - 넘기지 않는 키 중 워커 라이브러리가 읽을 수 있는 것: `OPENAI_BASE_URL`(Rust 전용으로 문서화, OpenAI SDK가 읽음 — 빈 값으로 넘기면 SDK가 깨지고 넘기기만 해도 LangChain `stream_usage` 기본값이 바뀌어 제외). 운영 `.env`에 `OPENAI_BASE_URL`을 설정했다면 워커는 이제 기본 OpenAI 주소를 씁니다.
  - 워커 코드가 새 설정을 읽게 되면 `compose.prod.yml`에도 추가해야 합니다. `tests/test_phase106_worker_env.py`가 빠진 키·남는 키·기본값 불일치를 잡습니다.
  ```env
  # server/.env (운영 예시)
  COMPOSE_PROFILES=local-db,py-ai
  AI_MENU_MODE=live
  AI_MENU_PIPELINE=deepagents
  PY_AI_WORKER_URL=http://ai-worker:8100
  PY_AI_WORKER_TOKEN=<openssl rand -hex 32 결과>
  PY_AI_WORKER_TIMEOUT_SECONDS=120
  ```

### 9.2 로컬 실행
```bash
# 1) 워커 기동 (포트 8100, Python 3.11+ / uv)
cd legacy/fastapi-server
uv sync --extra dev
uv run --env-file ../../server/.env uvicorn app.worker:app --host 127.0.0.1 --port 8100
curl http://127.0.0.1:8100/healthz            # {"status":"ok"}

# 2) Rust 서버를 워커에 연결 (server/.env 또는 환경 변수)
cd server
AI_MENU_PIPELINE=deepagents PY_AI_WORKER_URL=http://127.0.0.1:8100 PY_AI_WORKER_TOKEN=<같은 토큰> cargo run
```
- 컨테이너로 확인하려면: `COMPOSE_PROFILES=py-ai docker compose -f server/compose.prod.yml build ai-worker` 후 `up -d ai-worker` (Compose 내부 네트워크 전용이라 호스트에서 직접 `curl`할 수 없으므로 `docker compose ... exec ai-worker python -c "import urllib.request;print(urllib.request.urlopen('http://127.0.0.1:8100/healthz').read())"`로 확인).
- 키 없이 흐름만 확인할 때는 `AI_MENU_MODE=stub`이 Rust에서 바로 처리되어 워커를 호출하지 않는다는 점에 유의합니다(워커 계약 검증은 9.4의 테스트로 수행).

### 9.3 배포 (OCI VM)
- `compose.prod.yml`의 `ai-worker` 서비스: 프로필 `py-ai`(기본 비활성), `image: fridge-ai-worker:latest`(빌드 컨텍스트 `../legacy/fastapi-server`, `Dockerfile.worker`), 워커가 읽는 값만 `environment:`로(Phase 106, 9.1), 포트 미공개(`expose: 8100`, 내부 네트워크 전용), `mem_limit: 384m`, `oom_score_adj: 500`(Phase 106: 메모리 부족 시 `postgres`(`-900`)보다 먼저 정리), `GET /healthz` 헬스체크, 로그 `10MB × 3개` 로테이션. `api`는 `depends_on` 하지 않습니다.
- 켜기: VM `server/.env`에 `COMPOSE_PROFILES=...,py-ai`와 9.1의 변수를 설정 → `main` push 또는 `workflow_dispatch`로 재배포(CI가 프로필을 감지해 워커 이미지를 빌드·전달). `.env`만 바꾼 경우에도 워커 이미지가 VM에 없으므로 반드시 CI 재배포를 실행합니다.
- 끄기: `COMPOSE_PROFILES`에서 `py-ai` 제거(또는 `PY_AI_WORKER_URL` 비우기) 후 재배포. 즉시 끄려면 VM에서:
  ```bash
  C="docker compose -f server/compose.prod.yml"
  $C --profile py-ai rm -sf ai-worker   # 워커 컨테이너 중지·삭제
  $C up -d --no-build api               # PY_AI_WORKER_URL 을 비웠다면 api 재생성으로 설정 반영
  ```
- 메모리 예산 근거: [인프라 설계 5절 6항](../02-architecture/02-oci-always-free-infra.md).

### 9.4 워커 롤백
- **기능 롤백(가장 빠름)**: `PY_AI_WORKER_URL`을 비우거나 `AI_MENU_PIPELINE=fast`로 바꾸고 `api`를 재생성하면 워커 없이 `fast`로 동작합니다(앱·REST 계약 영향 없음).
- **이미지 롤백**: CI가 `fridge-ai-worker:<sha>` 태그를 함께 적재하므로 VM에서 이전 태그로 되돌립니다. 배포 후 정리 단계가 이미지별 최신 `<sha>` 태그 3개만 남기므로 되돌릴 수 있는 것은 직전 2개 배포까지입니다(Phase 37) (`docker image prune -f`는 태그 없는 이미지만 지우므로 이전 sha 태그는 남아 있음).
  ```bash
  docker image ls fridge-ai-worker                       # 이전 sha 태그 확인
  docker tag fridge-ai-worker:<이전-sha> fridge-ai-worker:latest
  docker compose -f server/compose.prod.yml up -d --no-build ai-worker
  ```
  같은 방식으로 `fridge-server:<이전-sha>`를 `latest`로 태그해 Rust API 이미지도 되돌릴 수 있습니다.

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2027-01-01 | **Phase 270** — `RATE_LIMIT_MENU_CATALOG_PER_MINUTE`(기본 30): 메뉴 바꾸기·골라서 만들기 요청 제한(IP 당 분당) | `server/.env.example`, `server/src/rate_limit.rs` |
| 2027-01-01 | **Phase 268** — `AI_LINK_SEARCH_RESERVE`(기본 4): 남은 하루 검색 횟수가 이 값 이하면 레시피 링크 검색을 건너뜀. 워커에는 `AI_MENU_PIPELINE`·`AI_MENU_RECURSION_LIMIT` 을 넘기지 않음(워커 환경 변수 39개). `AI_DECISION_MODE` 는 무시됨. 워커 의존성에서 `deepagents` 제거 | `server/.env.example`, `server/compose.prod.yml`, `legacy/fastapi-server/pyproject.toml` |
| 2027-01-01 | **Phase 267** — `AI_CATALOG_PARTIAL_FILL_ENABLED`(기본 true): 통과한 메뉴가 2개보다 적을 때 실제 요리 후보로 채움. false 면 이전 동작(api·ai-worker 모두 읽음, 워커 환경 변수 40개) | `server/.env.example`, `server/compose.prod.yml` |
| 2027-01-01 | **Phase 266** — 배포의 정리 단계: 제한 시간 5분, 백업이 실제로 만들어졌을 때만 적용, 6시간 안의 `_prescrub` 백업 재사용. `fetch_menu_traces.py --summary` 에 후보 선택·형식 거부 요약 | `.github/workflows/deploy-server.yml`, `scripts/fetch_menu_traces.py` |
| 2027-01-01 | 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침 | (문서) |
| 2027-01-01 | **Phase 264** — 가격 조사 제거: `AI_PRICE_SEARCH_RESERVE`·`DAISO_MCP_ENABLED`·`DAISO_MCP_BASE_URL`·`DAISO_MCP_TIMEOUT_SECONDS` 삭제(`.env` 에 남아 있어도 무시). 6.17 의 정리 명령이 동네·단골 마트·가격 값까지 지우고, 배포 때 자동 실행(바꿀 것이 있으면 `_prescrub` 백업 후 적용) | `server/.env.example`, `server/compose.prod.yml`, `.github/workflows/deploy-server.yml` |
| 2027-01-01 | **Phase 262** — 서버는 마트 MCP 를 더 부르지 않음(`DAISO_MCP_BASE_URL`·`DAISO_MCP_TIMEOUT_SECONDS` 는 워커의 편의점 상품 가격 조회에만 쓰임, 상품 이름만 보냄. 끄려면 `DAISO_MCP_ENABLED=false`) | `server/src/config.rs`, `server/.env.example` |
| 2027-01-01 | **Phase 258** — 6.17 예전 기록의 위치 좌표 지우기(`scrub-location-data`, 기본 미리보기) | `server/src/admin_scrub.rs` |
| 2027-01-01 | **Phase 257** — `AI_CATALOG_CHOICE_ENABLED`·`AI_CATALOG_PARTIAL_FILL_ENABLED`(기본 true): 추천 출력 형식의 후보 선택 칸. 업체가 형식을 거부하면 자동으로 기본 형식으로 돌아가지만, 추천이 느려지거나 실패가 늘면 false 로 끔(api·ai-worker 모두 읽음, 워커 환경 변수 42개) | `server/.env.example`, `server/compose.prod.yml` |
| 2026-12-31 | **Phase 252** — 6.16 에 `--summary`(최근 추천 요약: 목록 요리 비율, 목록 대체·다시 생성 횟수) | `scripts/fetch_menu_traces.py` |
| 2026-12-26 | **Phase 245** — `AI_PRICE_SEARCH_RESERVE`(기본 8, 0 이면 끔): 오늘 남은 웹검색 횟수가 이보다 적으면 가격 검색을 건너뛰고 레시피 검색에 남김 | `server/src/ai/agent.rs`, `server/.env.example` |
| 2026-12-26 | **Phase 244** — 6.16 AI 추천 실행 기록 보기(`scripts/fetch_menu_traces.py`) | `scripts/fetch_menu_traces.py` |
| 2026-12-25 | **Phase 241** — `DB_STATEMENT_TIMEOUT_MS`(30000)·`DB_LOCK_TIMEOUT_MS`(10000)·`DB_IDLE_IN_TX_TIMEOUT_MS`(60000): PostgreSQL 대기 제한(0 이하면 끔), `SLOW_REQUEST_LOG_MS`(1500): 느린 요청 기록 기준. 로그 줄 앞에 `req{id=… route=…}` 가 붙음 | `server/src/db/mod.rs`, `server/src/lib.rs`, `server/.env.example` |
| 2026-12-25 | **Phase 238** — 백업 버킷 객체 버전 관리와 이전 버전 30일 보관, 배포 때 이미지 파일을 VM 의 비공개 폴더(`~/.fridge_deploy.XXXXXX`)로, 호스트 키 미확인 경고(`OCI_SSH_KNOWN_HOSTS`) | `scripts/oci_backup_setup.py`, `.github/workflows/deploy-server.yml`, `setup-oci-backup.yml`, `backup-check.yml` |
| 2026-12-25 | **Phase 236** — `MENU_RECOMMENDATION_RETENTION_DAYS`(오래된 AI 추천 기록 정리, 기본 꺼짐·권장 180·최소 30, 가구별 최근 50개와 좋아요한 추천은 남김) | `server/src/services/retention.rs`, `server/.env.example` |
| 2026-12-25 | **Phase 233** — 6.15 서비스 상태 매일 확인(컨테이너·API 응답·인증서·디스크) | `scripts/check_health.sh`, `.github/workflows/backup-check.yml` |
| 2026-12-25 | **Phase 210** — 6.14 사진 백업 보완: 로컬 DB 없는 VM 에서도 실행, 버킷 `media/` 30일 보관 규칙, 7일마다 다시 올리기 | `scripts/backup_db.sh`, `scripts/backup_media.sh`, `scripts/oci_backup_setup.py` |
| 2026-12-25 | **Phase 207** — 6.14 올린 사진 백업·복원(매일 DB 백업 뒤, 바뀌었을 때만 묶음·원격 `media/`) | `scripts/backup_media.sh`, `scripts/backup_db.sh`, `scripts/check_backup.sh` |
| 2026-12-25 | **Phase 206** — 배포가 Caddyfile 을 무엇이든 띄우기 전에 검증(실패하면 이전 커밋으로 되돌림, 출력은 `~/fridge_deploy_logs/`), 바뀜 여부는 떠 있는 Caddy 가 읽은 파일과 비교 | `deploy-server.yml` |
| 2026-12-24 | **Phase 205** — 배포가 바뀐 Caddyfile 을 `caddy validate` 로 검증한 뒤 다시 시작하고 Caddy 를 거친 응답을 확인(실패하면 배포 실패). 백업 확인의 나이 한도를 25시간 "이상"으로. 올린 사진(`media_data`)은 백업 대상이 아님 | `deploy-server.yml`, `scripts/check_backup.sh`, `scripts/update_caddy.sh` |
| 2026-12-24 | **Phase 183** — 6.13 백업 확인 기준 25시간, 서비스 실패·`.env` 읽기 실패 표시, 배포 전 백업 제외 | `scripts/check_backup.sh` |
| 2026-12-23 | **Phase 182** — 6.13 백업 매일 확인 워크플로·점검 스크립트 | `scripts/check_backup.sh`, `.github/workflows/backup-check.yml` |
| 2026-12-22 | **Phase 180** — 6.12 배포할 때 Caddy 이미지 자동 갱신·되돌리기, PostgreSQL 수동 갱신 명령 | `scripts/update_caddy.sh` |
| 2026-12-22 | **Phase 179** — 6.11 운영 설정 점검 명령 `check-config`, 모르는 명령이면 종료 | `server/src/main.rs`, `server/src/config.rs` |
| 2026-12-22 | **Phase 178** — API·AI 워커·감시기 컨테이너에 `no-new-privileges`·권한 축소 | `server/compose.prod.yml` |
| 2026-12-22 | **Phase 176** — 관리 명령은 `/app/fridge-server`로 실행, 배포 실패 로그는 VM `~/fridge_deploy_logs/`, AI 워커·감시기 네트워크 분리, 주간 취약점 검사 | `server/compose.prod.yml`, `.github/workflows/` |
| 2026-12-22 | **Phase 173** — 6.10 계정 목록·삭제 명령 | `server/src/admin_users.rs` |
| 2026-12-22 | **Phase 166·168** — 공개된 예시 가입 코드는 운영에서 쓸 수 없음(새 값: `openssl rand -hex 12`), 기동 로그 경고(기본 DB 비밀번호, `APP_ENV=local`로 PostgreSQL 사용), 워크플로 액션 커밋 고정·Dependabot | `server/.env.example`, `server/src/config.rs`, `.github/` |
| 2026-12-18 | **Phase 164** — 새 마이그레이션 `0020_add_menu_feedback`(빈 테이블 `menu_feedback`와 인덱스 3개, 백필 없음, 서버 시작 때 자동 적용). 주기 정리에 365일 지난 메뉴 평가 삭제 추가(새 설정 없음) | `server/migrations/{postgres,sqlite}/0020_add_menu_feedback.sql`, `server/src/db/migrate.rs`, `server/src/jobs.rs`, `server/src/services/retention.rs` |
| 2026-12-18 | **Phase 157** — 6.9 재설정 명령의 리프레시 토큰 폐기에 비밀번호 변경 표시(`replaced_by_id = -1`) | `server/src/admin.rs` |
| 2026-12-18 | **Phase 154** — 6.9 비밀번호 재설정 명령 `fridge-server reset-password <아이디>`(표준 입력 한 줄, 가입과 같은 규칙·해시, 잠금 해제, 리프레시 토큰 모두 폐기, 실패 시 0이 아닌 종료 코드, `docker compose exec -T api` 예) | `server/src/admin.rs`, `server/src/main.rs` |
| 2026-12-18 | **Phase 148** — 9.1 워커 환경 변수에 `AI_DECISION_MODE`(기본 `rules`, `model`이면 애매할 때만 결정 모델) 추가, 워커가 받는 키 41개 | `server/compose.prod.yml`, `server/.env.example`, `legacy/fastapi-server/app/core/config.py` |
| 2026-12-18 | **Phase 145** — 새 마이그레이션 `0019_add_menu_prefs_cooked`(빈 테이블 `household_menu_preferences`·`menu_cooked_events`와 인덱스 3개, 백필 없음, 서버 시작 때 자동 적용). 주기 정리에 180일 지난 `요리했어요` 기록 삭제 추가(새 설정 없음) | `server/migrations/{postgres,sqlite}/0019_add_menu_prefs_cooked.sql`, `server/src/db/migrate.rs`, `server/src/jobs.rs`, `server/src/services/retention.rs` |
| 2026-12-16 | **Phase 141** — 새 마이그레이션 `0018_add_items_finished_ix`(인덱스 2개만, 백필 없음, 서버 시작 때 자동 적용). PostgreSQL에서 일반 `CREATE INDEX`라 만드는 동안 `items`·`menu_recommendations` 쓰기가 잠시 기다림(가정용 규모에서 1초 안팎) | `server/migrations/{postgres,sqlite}/0018_add_items_finished_ix.sql`, `server/src/db/migrate.rs` |
| 2026-12-15 | **Phase 137** — 새 설정 `IDEMPOTENCY_KEY_RETENTION_HOURS`(24), 새 마이그레이션 `0017_add_idempotency_keys`(빈 테이블, 서버 시작 때 자동 적용) | `server/src/config.rs`, `server/.env.example`, `server/migrations/{postgres,sqlite}/0017_add_idempotency_keys.sql` |
| 2026-12-15 | **Phase 129** — 새 설정 `RATE_LIMIT_MEDIA_UPLOAD_URL_PER_MINUTE`(20)·`MEDIA_MAX_PENDING_KEYS_PER_HOUSEHOLD`(20)·`MEDIA_MAX_PHOTOS_PER_HOUSEHOLD`(2000)·`ACTIVITY_LOG_RETENTION_DAYS`(365)·`FEATURE_REQUEST_RETENTION_DAYS`(365)·`SERVER_MAX_CONCURRENT_REQUESTS`(64). PostgreSQL 연결 대기 30초 → 10초, `/health` DB 확인 5초 캐시 | `server/src/config.rs`, `server/.env.example`, `server/src/db/mod.rs` |
| 2026-12-14 | 배포 실패 시 DB 마이그레이션 리비전이 바뀌었으면 자동 되돌리기를 하지 않고 새 버전을 둠(7절). | `.github/workflows/deploy-server.yml` |
| 2026-11-21 | OCI VM 배포 구성(`local-db` 테스트 ↔ OCI ADB 운영 전환), 운영 전환 전 보안 체크리스트 및 GitHub Actions 자동 배포 절차 추가 | `server/Dockerfile`, `server/entrypoint.sh`, `server/compose.prod.yml`, `server/Caddyfile`, `.github/workflows/deploy-server.yml`, `server/.env.example` |
| 2026-11-21 | 운영 전환 전 보안 체크리스트 강화 — 운영 환경 `JWT_SECRET_KEY`·`ALLOW_DEV_LOGIN` Fail-Fast 검증, `/health` 내부 예외 미노출, Uvicorn 신뢰 프록시 IP 제한 및 Caddy 보안 헤더/요청 크기 상한 추가 | `docs/04-guides/01-backend-setup.md` |
| 2026-11-21 | GitHub Actions CI/CD에서 `uv` 실행 시 `[project.optional-dependencies] dev`(`ruff`, `pytest`) 설치·실행을 위한 `--extra dev` 옵션 명세 추가 | `docs/04-guides/01-backend-setup.md` |
| 2026-11-22 | 신규 환경변수 RATE_LIMIT_ENABLED, RATE_LIMIT_AUTH_PER_MINUTE, RATE_LIMIT_JOIN_PER_MINUTE, FORWARDED_ALLOW_IPS(기본 172.16.0.0/12) 추가, Caddy 보안 헤더·1MB 요청 상한 적용. 운영 배포 시 ALLOW_DEV_LOGIN=false + 32자 이상 JWT_SECRET_KEY 미설정이면 기동 차단 | server/app/core/config.py, server/app/core/rate_limit.py, server/app/main.py, server/app/api/routers/auth.py, server/app/api/routers/households.py, server/Caddyfile, server/entrypoint.sh, server/tests/test_security_hardening.py |
| 2026-11-22 | 운영 도메인 `myfridges.duckdns.org` 확정 — `SITE_ADDRESS` 예시 반영 | `server/.env.example`, `docs/04-guides/01-backend-setup.md` |
| 2026-11-25 | Caddy 정적 APK 호스팅(`/releases/{$APK_DOWNLOAD_PATH:apk}/*`, `./releases:/srv/releases:ro`) 및 `APK_DOWNLOAD_PATH` 환경변수 설정 반영 | `server/compose.prod.yml`, `server/Caddyfile`, `server/.env.example`, `.gitignore`, `docs/04-guides/01-backend-setup.md` |
| 2026-11-30 | Alembic 리비전 ID 32자 제한(`alembic_version.version_num` `VARCHAR(32)`) 규칙 명시 및 `0006` 리비전 ID 단축(`0006_add_menu_recommendations`)·길이 회귀 테스트 추가 | `server/alembic/versions/0006_add_menu_recommendations.py`, `server/tests/test_db_and_health.py`, `docs/04-guides/01-backend-setup.md` |
| 2026-12-09 | **Phase 25 백엔드 Rust 전환 반영으로 전면 개편** — Rust 툴체인·`cargo run/test/fmt/clippy` 개발 절차, `DB_PROVIDER`(sqlite/postgres/supabase, Oracle 지원 종료)·URL 형식 호환·`SUPABASE_USE_TRANSACTION_POOLER`, 신규 환경 변수(`HOST`, `PORT`, `FORWARDED_ALLOW_IPS`, `OPENAI_BASE_URL`, `GEMINI_BASE_URL`, `RUST_LOG`), SQL 마이그레이션(`alembic_version` 호환, 기동 시 5회 재시도, `fridge-server migrate`, 추가 규칙), CI 이미지 빌드 → `docker save/load` 배포, FastAPI 롤백 절차 추가 | `server/`, `server/.env.example`, `.github/workflows/deploy-server.yml`, `legacy/fastapi-server/`, `docs/04-guides/01-backend-setup.md` |
| 2026-12-10 | **Phase 34 배포 파이프라인 결함 수정** — 7절: 원격 스크립트 stdin 소비 주의(`run -T`/`</dev/null`), 헬스체크 후 실행 이미지 ID 대조, `OCI_APP_DIR`의 `$HOME`/`~` 해석 규칙. 4절: `CORS_ALLOW_ORIGINS=*` 동작(요청 Origin 반사) 및 `.env` 중복 키 금지 | `.github/workflows/deploy-server.yml`, `.github/workflows/deploy-android-apk.yml`, `server/src/lib.rs` |
| 2026-12-09 | **Phase 26 Python AI 워커 반영** — 9절 신설(활성 조건·`PY_AI_WORKER_*` 환경 변수, 로컬 실행, `ai-worker` Compose 배포·켜기/끄기, 워커 기능·이미지 롤백), 4절 환경 변수 표(`AI_MENU_PIPELINE` 위임 동작, `PY_AI_WORKER_URL`/`TOKEN`/`TIMEOUT_SECONDS`), 6.3절 `py-ai` 프로필, 7절 CI(`worker-test` Job, `py-ai` 감지 시 워커 이미지 빌드·전달, 워커 헬스 경고 처리) 갱신 | `server/compose.prod.yml`, `server/.env.example`, `.github/workflows/deploy-server.yml`, `legacy/fastapi-server/app/worker.py`, `docs/04-guides/01-backend-setup.md` |
| 2026-12-10 | 9.4 이미지 롤백 범위 명시 — 배포 후 `fridge-server`·`fridge-ai-worker` 최신 `<sha>` 태그 3개만 유지, 7일 지난 빌드 캐시 삭제 (Phase 37) | `.github/workflows/deploy-server.yml` |
| 2026-12-10 | 6.6 일일 DB 자동 백업 추가 — VM에 `cron`이 없어 백업이 돌지 않던 문제를 systemd 타이머로 해결, 설치·복원 리허설·실제 복원 절차 (Phase 37) | `docs/04-guides/01-backend-setup.md`, `scripts/systemd/` |
| 2026-12-14 | **Phase 40 백업 원격 복사** — 6.7 신설: `scripts/upload_backup_oci.sh`(버킷 단위 쓰기 전용 PAR + `curl`, `Content-MD5` 검증, 재시도, 토큰 비로그), OCI 콘솔 버킷·PAR·수명 주기 규칙 설정, VM PAR 파일(`~/.config/fridge/oci_backup_par_url`) 등록, 원격 백업 복원·점검 절차 | `scripts/backup_db.sh`, `scripts/upload_backup_oci.sh`, `scripts/tests/test_upload_backup_oci.py`, `scripts/systemd/fridge-db-backup.service`, `docs/04-guides/01-backend-setup.md` |
| 2026-12-14 | **Phase 40 자동 설정** — 6.7에 GitHub Actions `Set up OCI Object Storage DB Backup`(ampere-watcher OCI 키 재사용·지문 재계산, 버킷·수명 주기·쓰기 전용 PAR 발급, VM 등록, 첫 업로드 확인) 절차 추가, 기존 콘솔 절차는 수동 대안으로 정리 | `.github/workflows/setup-oci-backup.yml`, `scripts/oci_backup_setup.py`, `scripts/tests/test_oci_backup_setup.py`, `docs/04-guides/01-backend-setup.md` |
| 2026-12-14 | 6.7 자동 설정 첫 실행 결과(VM에 OCI 개인 키 없음, OCI 변경 없음)와 대안 `OCI_BACKUP_PAR_URL` Secret 경로 추가 | `.github/workflows/setup-oci-backup.yml`, `docs/04-guides/01-backend-setup.md` |
| 2026-12-14 | **Phase 45 백업 복원 자동 검증** — 6.8 신설: 매일 백업 직후 임시 DB에 복원해 필수 테이블을 확인하고 삭제(`scripts/verify_backup.sh`), 원격 복사가 실패해도 검증 수행, 6.6 리허설·6.7 점검 항목 갱신 | `scripts/verify_backup.sh`, `scripts/backup_db.sh`, `scripts/tests/test_verify_backup.py`, `docs/04-guides/01-backend-setup.md` |
| 2026-12-14 | **Phase 56** — `AI_MENU_JOB_DEADLINE_SECONDS`(기본 240초, AI 메뉴 작업 전체 제한 시간) 추가, `PY_AI_WORKER_TIMEOUT_SECONDS` 초과 시 사용량 추정치 기록 명시 | `docs/04-guides/01-backend-setup.md`, `server/.env.example`, `server/src/config.rs` |
| 2026-12-14 | **Phase 57 배포·백업 운영 안정성** — 7절: VM을 워크플로 커밋(`GITHUB_SHA`)으로 맞춤, 실패 시 직전 커밋·이미지(`:previous`)로 되돌려 다시 기동(워크플로는 실패 유지), `deploy` Job을 `oci-vm-ops` 그룹으로 직렬화. 6.6: 백업 실패 판정(`local-db`인데 `postgres` 꺼짐 → 실패), 임시 파일 `trap` 삭제·하루 넘은 임시 파일 정리, `ExecStartPre`로 로그 폴더 보장·`backup.log` 5MB 넘김. 6.8: `verify_backup.sh` 같은 실패 규칙 | `.github/workflows/deploy-server.yml`, `.github/workflows/setup-oci-backup.yml`, `scripts/backup_db.sh`, `scripts/verify_backup.sh`, `scripts/systemd/fridge-db-backup.service`, `scripts/tests/test_backup_db.py` |
| 2026-12-15 | **Phase 71** — 4절 `CORS_ALLOW_ORIGINS=*`일 때 자격 증명 허용을 보내지 않음 | `server/src/lib.rs` |
| 2026-12-15 | **Phase 74** — 7절: 마이그레이션을 바꾸는 배포는 적용 전 즉시 백업(`_predeploy`), 외부 DB라 리비전을 모르면 마이그레이션 배포 실패 시 되돌리지 않음. 6.6: 검증된 최근 백업 1개 보관(`.verified` 표시), `BACKUP_TAG`·`UPLOAD_BACKUP` 환경 변수. `setup-oci-backup.yml`이 `verify_backup.sh`도 갱신 | `.github/workflows/deploy-server.yml`, `.github/workflows/setup-oci-backup.yml`, `scripts/backup_db.sh`, `scripts/tests/test_backup_db.py` |
| 2026-12-15 | **Phase 97** — Caddy 읽기 시간 제한·응답 헤더 대기 300초, `stop_grace_period: 30s`·서버 종료 대기 25초, APK 압축 제외, 주기 정리를 사진 정리 설정과 분리·보관 일수 최소 1일·회차별 패닉 격리, 마이그레이션 advisory lock·`lock_timeout`·버전 갱신 1행 확인 | `server/Caddyfile`, `server/compose.prod.yml`, `.github/workflows/deploy-server.yml`, `server/src/main.rs`, `server/src/lib.rs`, `server/src/jobs.rs`, `server/src/db/migrate.rs` |
| 2026-12-15 | **Phase 90** — `AUTH_HASH_MAX_CONCURRENCY`(기본 2) 추가. 운영(`APP_ENV`≠`local`)에서 `RATE_LIMIT_ENABLED=false`, `FORWARDED_ALLOW_IPS`에 `*`·`0.0.0.0/0`·`::/0`, `AUTH_MAX_FAILED_ATTEMPTS`(1~100)·`AUTH_LOCKOUT_MINUTES`(1~1440)·`JWT_ACCESS_EXPIRE_MINUTES`(1~1440)·`JWT_REFRESH_EXPIRE_DAYS`(1~365)·`AUTH_HASH_MAX_CONCURRENCY`(1~16) 범위 밖이면 기동 차단, 16자 미만 `PY_AI_WORKER_TOKEN`은 기동 로그 경고 | `server/src/config.rs`, `server/src/main.rs`, `server/.env.example` |
| 2026-12-15 | **Phase 76** — `AUTH_REFRESH_REUSE_GRACE_SECONDS` 기본 0 → 120초(회전 응답 유실 후 재시도 재발급), `.env.example`에 추가. 운영 `server/.env`에 0으로 지정돼 있으면 재발급이 꺼진 채로 남음 | `server/src/config.rs`, `server/.env.example` |
| 2026-12-15 | **Phase 87** — 4절 Python 워커 전용 `PY_AI_WORKER_MAX_CONCURRENCY`(기본 1, 넘으면 `503 WORKER_BUSY` → `fast` 대체)·`PY_AI_WORKER_MAX_BODY_BYTES`(기본 2MB, `413`) 추가 | `legacy/fastapi-server/app/core/config.py`, `legacy/fastapi-server/app/worker.py`, `server/.env.example` |
| 2026-12-15 | **Phase 99** — `server/.env.example`에 빠져 있던 설정 키 20개(`MEDIA_*` 7개, `RATE_LIMIT_MEDIA_UPLOAD_PER_MINUTE`·`RATE_LIMIT_DIAGNOSTIC_REPORT_PER_MINUTE`, `MAINTENANCE_MODE`·`MAINTENANCE_MESSAGE`, `MIN_ANDROID_VERSION_CODE`, `RELEASES_DIR`, `APK_DOWNLOAD_PATH`, `DIAGNOSTIC_REPORT_RETENTION_DAYS`·`DIAGNOSTIC_REPORT_MAX_CHARS`, `JWT_ALGORITHM`, `DB_ECHO`, `ORACLE_WALLET_DIR`·`ORACLE_WALLET_PASSWORD`)를 `config.rs` 기본값과 함께 주석으로 추가해 4절의 "전체 목록"과 맞춤(동작 변경 없음). 4절 표는 Rust에서 새로 쓰거나 의미가 바뀐 항목만 다루므로 그대로 둠 | `server/.env.example` |
| 2026-12-15 | **Phase 103** — 6.6 백업 서비스 `TimeoutStartSec=2h`. 6.7 PAR URL을 curl 표준 입력 설정(`-K -`)으로 넘기고 curl 오류는 토큰 가려 기록, 자동 설정의 수명 주기 정책은 기존 규칙과 합치고 `delete-old-db-backups`만 교체, Secret PAR 임시 파일 `trap` 삭제. 6.8 `verify_backup.sh` 건너뜀 종료 코드 3, `.verified`는 0일 때만 | `scripts/systemd/fridge-db-backup.service`, `scripts/upload_backup_oci.sh`, `scripts/oci_backup_setup.py`, `scripts/verify_backup.sh`, `scripts/backup_db.sh`, `.github/workflows/setup-oci-backup.yml` |
| 2026-12-15 | **Phase 106** — 6.3 OOM 우선순위(`postgres` `-900`, `ai-worker`·`ampere-watcher` `500`), 7절 배포 전 VM 디스크 확인(Docker 루트·`/tmp` 각 2048MB, 모자라면 업로드 전 실패)·감시기 빌드 실패는 경고만(이전 이미지 유지, 없으면 감시기만 띄우지 않음)·단계 번호 조정, 9.1·9.3 워커는 `env_file` 대신 워커가 읽는 40개 키만 `${KEY-기본값}`으로 받음(`JWT_SECRET_KEY`·`DATABASE_URL`·가입 코드·받은 편지함 키 제외) | `server/compose.prod.yml`, `.github/workflows/deploy-server.yml`, `server/ampere-watcher/`, `legacy/fastapi-server/tests/test_phase106_worker_env.py` |
| 2026-12-15 | **Phase 119** — 4절 Python 워커 `LOG_LEVEL`(기본 INFO, `logging.basicConfig`) 추가. 6.5 로그 규칙: AI 오류 원문은 응답에 싣지 않고 가려서 로그에만, AI 작업 로그 `ai_job` 구간·워커 `X-Request-ID`, 처리기 패닉 내용 기록, 중복 키 충돌 debug | `server/src/routes/menu_recommendations.rs`, `server/src/ai/worker.rs`, `server/src/error.rs`, `server/src/lib.rs`, `legacy/fastapi-server/app/worker.py` |
