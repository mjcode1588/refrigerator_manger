# 02. OCI Always Free 및 무료 DB 인프라 설계

> **상태**: 초안 (Draft)  
> **최종 수정일**: 2026-12-15  
> **관련 문서**: [전체 시스템 아키텍처](./01-system-architecture.md), [백엔드 개발·배포 가이드](../04-guides/01-backend-setup.md)

---

## 1. 핵심 원칙: 100% 무과금(Zero-Cost) 및 DB 선택 유연성

본 프로젝트의 API 서버(Phase 25부터 Rust `fridge-server`)는 **OCI Always Free Compute VM**에서 운영하며, 데이터베이스는 **PostgreSQL**을 사용합니다. 아래 무료 옵션 중 하나를 `.env` 설정만으로 선택·교체할 수 있습니다.

- **Option A (현재 운영)**: **VM 내 Docker PostgreSQL 16** (`compose.prod.yml` `local-db` 프로필) — 추가 비용·외부 의존 없음, Boot Volume 내 저장
- **Option B (대안)**: **Supabase (Free Tier PostgreSQL)** — 표준 PostgreSQL 15+, 대시보드/테이블 뷰어 편리, 간편한 연결 문자열

> [!NOTE]
> **OCI Autonomous Database(Oracle)는 Phase 25(2026-12-09) Rust 서버 전환으로 지원을 종료했습니다.** 기존 "2단계: Oracle ADB 운영 전환" 계획은 폐기되었으며, `DB_PROVIDER=oracle`이면 서버가 기동하지 않습니다.

> [!IMPORTANT]
> 어떤 DB를 선택하든 **유료 옵션(Pro 플랜 자동 업그레이드, 유료 Load Balancer, NAT Gateway 등)은 절대 활성화하지 않으며**, OCI 콘솔에 **월 \$1 Budget Alert**를 필수 등록합니다.

---

## 2. 공통 컴퓨팅 인프라 (OCI Always Free)

| 리소스 | 사양 (Always Free 한도) | 용도 | 주의사항 |
|---|---|---|---|
| **Compute VM** | `VM.Standard.E2.1.Micro` (AMD 1/8 OCPU, 1GB RAM + 2GB Swap) 또는 `VM.Standard.A1.Flex` (ARM Ampere, 1~2 OCPU / 6~12GB RAM) | Rust API 서버(`fridge-server`) + Caddy(HTTPS) + PostgreSQL 컨테이너 실행, 선택적으로 Python AI 워커(`ai-worker`, 프로필 `py-ai`) (OS: Oracle Linux 9, `opc` 계정) | Boot Volume 50GB 이하 유지 (현재 46.6GB, 총 Block Volume 무료 한도 200GB). `ap-tokyo-1` 리전 `A1.Flex` 재고 부족 시 `E2.1.Micro` 우선 사용 |
| **VCN / Subnet** | VCN `RefriManager` (`10.0.0.0/16`), Public Subnet (`10.0.0.0/24`), Internet Gateway 1개 | 외부 HTTP/HTTPS(80, 443) 및 SSH(22) 인바운드, 외부 DB/OAuth 아웃바운드 | NAT Gateway는 유료이므로 사용 금지. OS `firewalld`에서도 `http`/`https` 개방 필수 |
| **Reverse Proxy** | VM 내부 Caddy (Let's Encrypt 자동 TLS) | 무료 HTTPS 종단 | 유료 OCI Load Balancer 대체 |
| **Object Storage** | **OCI Object Storage (Always Free 20GB)** | 품목 상세(`1280px`)·썸네일(`400px`) WebP 이미지 저장, **일일 DB 백업 원격 복사**(버킷 `fridge-db-backups`, 쓰기 전용 PAR, Phase 40) | Pre-signed URL(PAR) 직전송으로 1GB RAM VM 부하 우회. 미연동 시 VM 볼륨(`/data/media`) + Caddy 정적 서빙 대안 사용 |
| **Outbound Data** | 월 10TB 무료 | API JSON 트래픽, 외부 DB 통신 및 이미지 서빙 | 클라이언트 WebP 2단계 압축으로 트래픽 최소화 |

---

## 3. DB 옵션 비교 및 제약 사항

| 비교 항목 | Option A: VM 내 Docker PostgreSQL (현재 운영) | Option B: Supabase (Free Tier PostgreSQL) |
|---|---|---|
| **DB 엔진** | PostgreSQL 16 (`postgres:16-alpine`) | PostgreSQL |
| **무료 스토리지** | VM Boot Volume 범위 내 (`postgres_data` 볼륨) | **500MB** (텍스트 재고/이력 기준 가족용으로 충분) |
| **네트워크 지연** | 동일 VM 내부 Docker 네트워크 | OCI VM → Supabase 리전(예: Seoul `ap-northeast-2`) 경유 |
| **접속 방식** | `postgres:5432` (외부 포트 미노출) | Supavisor Connection Pooler (IPv4 호환 포트 `6543`/`5432`, SSL 필수) |
| **비활성 자동 중지** | 없음 | **7일 연속 비활성 시 프로젝트 일시정지(Pause)** |
| **주의 사항** | 1GB RAM 공유 및 백업 책임(`scripts/backup_db.sh`) | Free 플랜은 한도 도달 시 차단(과금 없음), 결제 카드 미등록 유지 |

---

## 4. 네트워크 및 보안 아키텍처

```mermaid
flowchart LR
    INTERNET["Android App (Internet)"] -->|HTTPS 443| IGW["OCI Internet Gateway"]
    IGW --> NSG["Security List / NSG\n(TCP 80, 443 허용\nSSH 22는 본인 IP만)"]
    NSG --> VM["OCI Compute VM\nCaddy(443) -> Rust API(api:8000)\n-> PostgreSQL(postgres:5432, 내부 전용)\n-> (선택) AI 워커(ai-worker:8100, 내부 전용)"]
    VM -.->|Option B: SSL 5432/6543\nSupavisor Pooler| SUPA[("Supabase PostgreSQL\n(Free Tier)")]
```

---

## 5. 무료 티어 운영 시 필수 대응 전략

1. **7일 미사용 자동 일시정지(Auto-Pause) 대응 (Supabase 사용 시)**:
   - Supabase Free Tier는 **7일간 DB 활동이 없으면 자동으로 일시정지**됩니다.
   - **대응**: OCI Compute VM의 `cron`에서 매일 1회 API 서버 `/api/v1/health`를 호출하여 DB 연결 헬스체크 쿼리를 실행함으로써 자동 중지를 방지합니다.
2. **Supabase IPv4/IPv6 및 Connection Pooler 주의**:
   - OCI Compute VM 기본 환경이 IPv4 전용인 경우, Supabase Direct Connection(IPv6 전용인 경우 있음) 대신 **Supavisor Session/Transaction Pooler(IPv4 지원)** URL을 사용해야 합니다.
   - Transaction Pooler(`6543`) 사용 시 Prepared Statement 충돌을 방지하기 위해 `SUPABASE_USE_TRANSACTION_POOLER=true`(SQLx statement cache 비활성화)를 설정하거나 Session Pooler(`5432`)를 사용합니다.
3. **스토리지 한도 및 이미지 용량 관리 (1GB RAM VM · 무료 티어 보호)**:
   - 품목 이미지 바이너리는 DB에 절대 저장하지 않으며(`items` 테이블에는 `detail_image_key` / `thumb_image_key` 키만 저장), 실제 파일은 **OCI Object Storage (Always Free 20GB)** 또는 VM 내 상한 격리 디렉토리(`/data/media`)에 저장합니다.
   - **클라이언트 선(先)압축 필수**: 1GB RAM VM의 OOM 방지를 위해 리사이징·WebP 인코딩은 반드시 Android 앱에서 수행합니다.
     - 상세페이지용(`detail`): 긴 변 `1280px`, WebP(품질 80%), 서버 업로드 상한 **`500KB`**
     - 목록 카드용(`thumb`): 긴 변 `400px`, WebP(품질 72%), 서버 업로드 상한 **`100KB`**
   - **계층형 수명주기(Tiered TTL) 자동 정리**:
     - `ACTIVE`(보관 중): `detail` + `thumb` 모두 유지
     - `CONSUMED`(소비) / `DISCARDED`(폐기) 후 **30일 경과**: 고해상도 `detail` 이미지 자동 삭제(이력 확인용 `thumb`만 유지하거나 정책에 따라 일괄 삭제)
     - 품목 영구 삭제(`DELETE`): 연결된 이미지 즉시 삭제
   - `activity_logs` 변경 이력은 90~180일 보관 후 오래된 로그를 정리하는 배치/정책을 둡니다.
4. **Compute VM 유휴 회수 및 빠른 복구**:
   - 서버 실행 환경은 Docker Compose(`server/compose.prod.yml`)로 코드화하여 VM 재생성 시 10분 내 복구 가능하게 유지합니다.
5. **1GB RAM VM 메모리 절감 (Phase 25)**:
   - API 서버를 Rust 단일 바이너리로 전환해 Python 런타임 대비 상주 메모리·콜드스타트·이미지 크기를 줄였습니다.
   - Rust 릴리스 빌드는 VM에서 하지 않고 GitHub Actions에서 이미지를 빌드해 `docker save/load`로 전달합니다(6절).
6. **Python AI 워커 메모리 예산 및 프로필 (Phase 26)**:
   - `deepagents` 파이프라인용 Python 워커(`ai-worker`)는 Compose 프로필 **`py-ai`로 기본 비활성**입니다. `server/.env`의 `COMPOSE_PROFILES`에 `py-ai`를 추가한 경우에만 기동합니다(예: `COMPOSE_PROFILES=local-db,py-ai`, Supabase 사용 시 `COMPOSE_PROFILES=py-ai`). 워커를 켰다면 `AI_MENU_PIPELINE=deepagents`, `PY_AI_WORKER_URL=http://ai-worker:8100`, `PY_AI_WORKER_TOKEN`도 함께 설정합니다.
   - **1GB VM(E2.1.Micro) 메모리 예산(대략치)**:

     | 구성 요소 | 상주 메모리(대략) | 제한 |
     |---|---|---|
     | OS + Docker 데몬 | ~250MB | — |
     | `api` (Rust `fridge-server`) | ~50MB | `mem_limit: 256m` (Phase 57) |
     | `caddy` | ~30MB | `mem_limit: 128m` (Phase 57) |
     | `postgres` (`local-db` 프로필) | ~100MB, 매일 백업 복원 검증 시 증가 | 없음 (아래 참고) |
     | `ampere-watcher` | ~60MB | `mem_limit: 256m` |
     | **`ai-worker`** (`py-ai` 프로필, Python + LangGraph/DeepAgents) | ~200MB, 추천 실행 시 피크 증가 | **`mem_limit: 384m`** |

   - **한도 설정 기준 (Phase 57)**: `api`·`caddy`는 상주 메모리의 4~5배로 잡아 정상 동작에는 걸리지 않고, 누수·폭주 시 해당 컨테이너만 OOM 종료 후 `restart: unless-stopped`로 재기동되도록 했습니다. `postgres`는 한도를 두지 않습니다 — 매일 백업 복원 검증(`scripts/verify_backup.sh`)이 같은 컨테이너에서 임시 DB에 전체 백업을 복원하므로 피크를 예측하기 어렵고, 한도에 걸리면 운영 DB가 강제 종료되기 때문입니다. 한도는 예약이 아니라 상한이므로 합계(최대 1,024MB)가 RAM을 넘어도 문제없습니다.
   - **OOM 우선순위 (Phase 106)**: 한도와 별개로 VM 전체 메모리가 모자라면 커널 OOM killer 가 가장 큰 프로세스를 고르는데, 1GB VM 에서는 Postgres 가 먼저 죽을 수 있습니다. `postgres`에 `oom_score_adj: -900`(거의 마지막 대상), 다시 띄우면 되는 `ai-worker`·`ampere-watcher`에 `oom_score_adj: 500`(먼저 정리 대상)을 둡니다. `api`·`caddy`는 기본값(0)입니다. Postgres 메모리 설정 자체는 바꾸지 않았습니다.
   - **컨테이너 로그 (Phase 57)**: 모든 서비스에 Docker 로그 크기 제한을 둡니다 — `api`·`caddy`·`postgres`·`ai-worker` `10MB × 3개`, `ampere-watcher` `5MB × 2개`(최대 약 125MB).
   - 워커가 한도를 넘으면 워커 컨테이너만 OOM 종료되고 `restart: unless-stopped`로 재기동되며, 그동안 Rust API는 `fast` 파이프라인으로 폴백해 서비스가 유지됩니다(`api`는 워커에 `depends_on`하지 않음). 스왑(2GB) 사용이 잦으면 워커를 끄거나 `A1.Flex`(6GB 이상)로 이전한 뒤 켜는 것을 권장합니다.
   - **워커 환경 변수 (Phase 106)**: 워커는 `server/.env` 전체(`env_file`)를 받지 않고, 워커 코드가 실제로 읽는 설정 39개만 `environment:`로 받습니다(`APP_ENV`, `PY_AI_WORKER_TOKEN`·`PY_AI_WORKER_MAX_*`, OpenAI·Gemini 키·모델·한도, `AI_*` 추천·라우팅 설정, `YOUTUBE_*` — `DAISO_MCP_*` 3개는 Phase 264에서 제거, 목록은 [백엔드 가이드 9.1](../04-guides/01-backend-setup.md)). 값은 Compose 보간 `${KEY-기본값}`으로 같은 `server/.env`에서 읽으므로 `.env` 작성법은 그대로입니다. `JWT_SECRET_KEY`·`DATABASE_URL`·`FAMILY_REGISTRATION_CODE`·`INBOX_READ_KEY` 등은 워커 컨테이너에 들어가지 않습니다.
   - 워커 포트(`8100`)는 호스트·외부에 공개하지 않고 Compose 내부 네트워크에서만 `api`가 호출하므로 Security List 변경은 필요 없습니다. 추가 OCI 리소스·과금도 없습니다.

---

## 6. 현재 구성된 배포·CI/CD 환경 (2026-11-21 기준)

- **리전 / 네트워크**: `ap-tokyo-1` (Japan East Tokyo), VCN `RefriManager` (Security List 인바운드 TCP `22`, `80`, `443` 허용)
- **컴퓨트 인스턴스**: `VM.Standard.E2.1.Micro` (Oracle Linux 9, Boot Volume 46.6GB, Swap 2GB 추가 권장)
- **운영 DB**: `server/.env`에 `COMPOSE_PROFILES=local-db`, `DB_PROVIDER=postgres`를 지정해 VM 내부 Docker PostgreSQL(`postgres:16-alpine`)을 운영 DB로 사용합니다. (기존 "2단계: OCI Autonomous DB 전환" 계획은 Phase 25에서 폐기 — Rust 서버는 Oracle 미지원. 필요 시 Supabase로만 교체)
- **API 서버**: Rust `fridge-server` 이미지(`fridge-server:latest`)를 `compose.prod.yml`의 `api` 서비스로 실행하며, 기동 시 DB 마이그레이션(`alembic_version` 호환)을 자동 적용합니다. FastAPI 서버는 `legacy/fastapi-server/`에 롤백용으로만 보존합니다.
- **자동 배포 (CI/CD)**: `.github/workflows/deploy-server.yml`
  - PR·`main` push: `cargo fmt` / `cargo clippy -D warnings` / `cargo test`(SQLite + PostgreSQL 서비스 컨테이너)
  - `main` push: SSH로 VM 아키텍처(`uname -m`) 확인 → Buildx로 이미지 빌드(1GB VM에서 Rust 컴파일 회피) → `docker save | gzip` → `scp` → VM에서 `docker load` → `git reset --hard <워크플로 커밋>`(Phase 57, 이미지와 같은 커밋) → `docker compose -f server/compose.prod.yml up -d --no-build` → `/api/v1/health` 헬스체크 루프. 실패하면 직전 커밋·이미지(`fridge-server:previous`)로 되돌려 다시 기동하고 워크플로는 실패로 끝납니다. VM을 건드리는 `deploy` Job과 `setup-oci-backup.yml`은 같은 `concurrency` 그룹 `oci-vm-ops`로 하나씩만 실행됩니다.
  - (Phase 106) 이미지 업로드 전에 VM의 Docker 루트(`docker info`의 `DockerRootDir`, 없으면 `/var/lib/docker`·`/`)와 `/tmp` 여유 공간이 각각 2048MB 이상인지 확인하고, 모자라면 아무것도 바꾸지 않고(업로드·`git reset` 전) 실패로 끝납니다.
  - (Phase 26) PR·`main` push에서 `legacy/fastapi-server` `ruff check` + AI 워커 pytest를 Rust 테스트와 병렬로 실행합니다. 배포 시 VM `server/.env`의 `COMPOSE_PROFILES`에 `py-ai`가 있을 때만 워커 이미지(`fridge-ai-worker`)도 CI에서 빌드해 같은 방식(`docker save/load`)으로 전달하며, 프로필이 꺼져 있으면 기존 배포 경로와 동일합니다(판별 SSH 1회만 추가).
  - 롤백 절차: [백엔드 개발·배포 가이드 8절](../04-guides/01-backend-setup.md#8-롤백-절차-fastapi-서버로-되돌리기)

---

## 7. OCI Ampere(A1) 자리 감시 서비스 (`ampere-watcher`)

현재 운영 VM(`VM.Standard.E2.1.Micro`)보다 사양이 큰 Always Free Ampere 인스턴스(`VM.Standard.A1.Flex`, 무료 한도 총 4 OCPU / 24GB)는 리전 용량이 부족해 생성이 자주 실패합니다(`Out of host capacity`). 자리가 났을 때 바로 알 수 있도록 감시 컨테이너를 API 서버와 함께 운영합니다.

- **실행 방식**: `server/compose.prod.yml`의 `ampere-watcher` 서비스. 별도 실행 절차 없이 Docker Compose로 API 서버와 함께 뜹니다.
  - 빌드: `server/ampere-watcher/Dockerfile` (`python:3.12-slim` + `oci` SDK `2.194.0` 고정(Phase 106), 열린 포트 없음)
  - 리소스: `mem_limit: 256m`, `oom_score_adj: 500`(Phase 106), `restart: unless-stopped`, 로그 `5MB × 2개` 로테이션
  - 배포: `.github/workflows/deploy-server.yml`이 VM에서 `ampere-watcher` 이미지를 재빌드 (`api` 이미지는 CI에서 빌드해 전달). (Phase 106) 빌드가 실패해도 API 배포는 계속되며 `::warning::`만 남기고 이전 감시기 이미지로 띄웁니다. 이전 이미지도 없으면(첫 배포) 그 배포에서는 감시기를 띄우지 않습니다(`--scale ampere-watcher=0`).
  - 메모리 (Phase 106): OCI SDK는 감시를 실제로 시작할 때(`notify`/`launch`)만 불러옵니다. 설정이 없거나 `mode = "off"`이면 SDK를 불러오지 않습니다.
- **동작 모드** (`config.toml`의 `mode`):
  - `off`: 감시하지 않음
  - `notify`: 용량 리포트 API로 자리 여부만 확인하고 알림 (리전 전체 기준이라 무료 계정은 AVAILABLE이어도 실제 생성이 실패할 수 있음)
  - `launch`: 인스턴스 생성을 직접 시도하고 성공 시 알림 (무료 계정에 권장). `display_name`과 같은 이름의 인스턴스가 이미 있으면 생성하지 않음
  - 확인 주기 `interval_seconds` 최소 30초(권장 60초, 너무 짧으면 OCI 429), 재알림 간격 `renotify_minutes`
- **알림 채널**: 이메일(SMTP), 텔레그램, 디스코드 웹훅, ntfy 중 `enabled = true`인 채널로 발송
- **설정·비밀 관리**:
  - 설정 파일은 VM의 `server/ampere-watcher/config/config.toml`(예시: `config.example.toml`)과 OCI API 개인 키 `config/oci_api_key.pem`이며, 컨테이너 `/config`에 읽기 전용으로 마운트됩니다.
  - `config/` 내용은 `.gitignore`로 제외되어 git에 올라가지 않고, 배포 시 `git reset --hard`에도 지워지지 않습니다. 권한은 `chmod 600`으로 둡니다.
  - OCI 인증은 API 키(`auth = "api_key"`) 또는 인스턴스 주체(`auth = "instance_principal"`)를 지원합니다.
- **안전 장치**: 설정 파일이 없거나 할 일이 끝나면 종료하지 않고 대기하므로 재시작 루프가 생기지 않고, API 서버 배포에 영향을 주지 않습니다.
- **운영 명령** (저장소 루트에서, `C="docker compose -f server/compose.prod.yml"`):
  - `$C run --rm ampere-watcher --test-notify`: 알림 채널 확인
  - `$C run --rm ampere-watcher --once`: OCI 연결 확인(1회 조회)
  - `$C restart ampere-watcher`: 설정 변경 반영
  - `$C logs -f ampere-watcher`: 로그 확인
- 상세 설정 절차: [`server/ampere-watcher/README.md`](../../server/ampere-watcher/README.md)

---

## 변경 이력

| 날짜 | 변경 내용 | 주요 파일 |
|---|---|---|
| 2026-11-21 | 실제 생성된 OCI 리소스(`ap-tokyo-1`, VCN `RefriManager`, `VM.Standard.E2.1.Micro` / Oracle Linux 9) 및 2단계 DB 전환·CI/CD 구성 반영 | `docs/02-architecture/02-oci-always-free-infra.md` |
| 2026-11-21 | 품목 사진 등록·상세페이지 조회를 위한 2단계 WebP 규격(`detail 1280px` + `thumb 400px`), OCI Object Storage(20GB Always Free)/Pre-signed URL 및 소비·폐기 후 30일 TTL 정리 정책 반영 | `docs/02-architecture/02-oci-always-free-infra.md` |
| 2026-12-08 | OCI Ampere(A1) 자리 감시/알림 서비스 `ampere-watcher`(Docker Compose 서비스, notify/launch 모드, 알림 채널, VM 전용 설정·키 관리, CI 재빌드) 반영 | `server/ampere-watcher/`, `server/compose.prod.yml`, `.github/workflows/deploy-server.yml`, `.gitignore` |
| 2026-12-09 | **Phase 25 백엔드 Rust 전환 반영** — Oracle ADB 지원 종료 및 2단계 ADB 운영 전환 계획 폐기(운영 DB는 VM 내 Docker PostgreSQL, 대안 Supabase), DB 옵션 비교표·네트워크 구성도 갱신, CI 이미지 빌드 → `docker save/load` 배포 흐름 및 롤백 절차 링크 반영 | `server/compose.prod.yml`, `server/Dockerfile`, `.github/workflows/deploy-server.yml`, `docs/02-architecture/02-oci-always-free-infra.md` |
| 2026-12-09 | **Phase 26 Python AI 워커 반영** — 5절 6항 신설(`py-ai` 프로필 기본 비활성, 1GB VM 메모리 예산표, `ai-worker` `mem_limit: 384m`, OOM 시 `fast` 폴백), 컴퓨트 표·네트워크 구성도에 내부 전용 `ai-worker:8100` 추가, 6절 CI(워커 ruff·pytest, `py-ai` 시에만 워커 이미지 전달) 반영 | `server/compose.prod.yml`, `server/.env.example`, `.github/workflows/deploy-server.yml`, `docs/02-architecture/02-oci-always-free-infra.md` |
| 2026-12-14 | **Phase 40** — Object Storage 용도에 일일 DB 백업 원격 복사(버킷 `fridge-db-backups`, 쓰기 전용 PAR, 90일 수명 주기 권장) 추가. 절차: `01-backend-setup.md` 6.7 | `docs/02-architecture/02-oci-always-free-infra.md` |
| 2026-12-14 | **Phase 57** — 5절 메모리 예산표에 `api` `256m`·`caddy` `128m` 한도 추가(`postgres`는 백업 복원 검증 때문에 한도 없음), 전 서비스 로그 크기 제한, 6절 배포 흐름에 워크플로 커밋 고정·실패 시 되돌리기·`oci-vm-ops` 동시 실행 방지 반영 | `server/compose.prod.yml`, `.github/workflows/deploy-server.yml`, `docs/02-architecture/02-oci-always-free-infra.md` |
| 2026-12-15 | **Phase 106** — 5절 OOM 우선순위(`postgres` `oom_score_adj: -900`, `ai-worker`·`ampere-watcher` `500`)·워커 환경 변수 최소화(`env_file` 대신 워커가 읽는 40개만 `${KEY-기본값}`), 6절 배포 전 VM 디스크 확인(Docker 루트·`/tmp` 각 2048MB), 7절 감시기 OCI SDK 필요할 때 불러오기·`oci==2.194.0` 고정·빌드 실패는 경고만 | `server/compose.prod.yml`, `server/ampere-watcher/`, `.github/workflows/deploy-server.yml` |
| 2027-01-01 | 본문 정리 — 제거된 위치·동네·가격 기능 설명을 현재 동작으로 고침 | (문서) |
