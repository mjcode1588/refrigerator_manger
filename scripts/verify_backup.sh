#!/usr/bin/env bash
# DB 백업 복원 검증 (Phase 45)
# 최신 백업(또는 인자로 준 파일)을 임시 DB에 실제로 복원해 보고, 주요 테이블이 들어 있는지 확인한 뒤 임시 DB를 지운다.
# 운영 DB는 읽기(행 수 조회)만 한다. backup_db.sh 가 백업·원격 복사 뒤에 호출한다.
# 수동 실행: scripts/verify_backup.sh [백업 파일]. 절차: docs/04-guides/01-backend-setup.md 6.8
#
# 종료 코드 (Phase 103): 0 = 복원 검증 성공, 1 = 검증 실패, 3 = 검증하지 않고 건너뜀
#   (검증할 PostgreSQL 백업이 없음 / local-db 프로필 없이 postgres 컨테이너가 꺼져 있음).
#   호출하는 쪽은 0일 때만 "검증됨"으로 표시해야 한다.
#
# 환경 변수
#   BACKUP_DIR         백업 폴더 (기본 ~/fridge_backups)
#   REQUIRED_TABLES    반드시 복원돼야 하는 테이블 (기본 "users households items")
#   VERIFY_PG_MODE     docker(기본): compose 의 postgres 컨테이너 안에서 psql 실행
#                      direct: 이 셸의 psql 을 PGHOST/PGPORT 로 직접 실행 (테스트용)

set -euo pipefail

APP_DIR="${APP_DIR:-$(cd "$(dirname "$0")/.." && pwd)}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/fridge_backups}"
COMPOSE_FILE="${APP_DIR}/server/compose.prod.yml"
ENV_FILE="${APP_DIR}/server/.env"
REQUIRED_TABLES="${REQUIRED_TABLES:-users households items}"
VERIFY_PG_MODE="${VERIFY_PG_MODE:-docker}"

# Phase 103: 건너뜀은 성공(0)과 구분한다
SKIP_EXIT=3

log() { echo "[$(date -u '+%F %T UTC')] $*"; }
fail() { log "VERIFY FAILED: $*" >&2; exit 1; }

read_env_value() {
  local key="$1" default_val="$2" line val
  [ -f "${ENV_FILE}" ] || { printf '%s' "${default_val}"; return; }
  line="$(grep -E "^[[:space:]]*${key}=" "${ENV_FILE}" | tail -n 1 || true)"
  [ -n "${line}" ] || { printf '%s' "${default_val}"; return; }
  val="${line#*=}"
  val="${val%$'\r'}"
  if [[ "${val}" =~ ^\"(.*)\"$ ]]; then
    val="${BASH_REMATCH[1]}"
  elif [[ "${val}" =~ ^\'(.*)\'$ ]]; then
    val="${BASH_REMATCH[1]}"
  fi
  printf '%s' "${val:-$default_val}"
}

POSTGRES_USER="${POSTGRES_USER:-$(read_env_value POSTGRES_USER fridge_user)}"
POSTGRES_DB="${POSTGRES_DB:-$(read_env_value POSTGRES_DB fridge)}"

# 실행 중인 compose 서비스 목록에 postgres 가 있는지 (파이프 + grep -q 의 SIGPIPE 경합을 피하려고 출력을 먼저 받는다)
postgres_running() {
  command -v docker >/dev/null 2>&1 || return 1
  local services
  services="$(docker compose -f "${COMPOSE_FILE}" ps --status running --services 2>/dev/null || true)"
  [[ $'\n'"${services}"$'\n' == *$'\npostgres\n'* ]]
}

profile_enabled() {
  local profiles="${COMPOSE_PROFILES:-$(read_env_value COMPOSE_PROFILES "")}"
  # pipefail 에서 `... | grep -q` 는 grep 이 먼저 끝나면 앞 명령이 SIGPIPE 로 실패해 거짓이 될 수 있어 파이프 없이 비교한다
  profiles="$(printf '%s' "${profiles}" | tr -d "\"' \r")"
  [[ ",${profiles}," == *",$1,"* ]]
}

# psql 실행 위치를 한곳에서 정한다 (표준 입력은 그대로 전달)
pg_psql() {
  if [ "${VERIFY_PG_MODE}" = "direct" ]; then
    psql -U "${POSTGRES_USER}" -v ON_ERROR_STOP=1 -X -q "$@"
  else
    docker compose -f "${COMPOSE_FILE}" exec -T postgres \
      psql -U "${POSTGRES_USER}" -v ON_ERROR_STOP=1 -X -q "$@"
  fi
}

# 1) 대상 백업 파일
BACKUP_FILE="${1:-}"
if [ -z "${BACKUP_FILE}" ]; then
  BACKUP_FILE="$(find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'fridge_pg_*.sql.gz' 2>/dev/null | sort | tail -n 1 || true)"
fi
if [ -z "${BACKUP_FILE}" ]; then
  log "No PostgreSQL backup (fridge_pg_*.sql.gz) in ${BACKUP_DIR}; skipping verification."
  exit "${SKIP_EXIT}"
fi
[ -f "${BACKUP_FILE}" ] || fail "backup file not found: ${BACKUP_FILE}"
[ -s "${BACKUP_FILE}" ] || fail "backup file is empty: ${BACKUP_FILE}"
gzip -t "${BACKUP_FILE}" 2>/dev/null || fail "backup file is not a valid gzip archive: ${BACKUP_FILE}"

if [ "${VERIFY_PG_MODE}" != "direct" ]; then
  if ! command -v docker >/dev/null 2>&1 || \
     ! postgres_running; then
    # Phase 57: 로컬 PostgreSQL 을 쓰도록 설정됐는데 꺼져 있으면 검증하지 못한 것이므로 실패
    if profile_enabled local-db; then
      fail "COMPOSE_PROFILES includes local-db but the postgres container is not running"
    fi
    log "PostgreSQL container is not running (COMPOSE_PROFILES without local-db); skipping verification."
    exit "${SKIP_EXIT}"
  fi
fi

# 2) 임시 DB에 복원 (끝나면 성공·실패와 무관하게 삭제)
TMP_DB="fridge_verify_$(date -u '+%Y%m%d%H%M%S')_$$"
cleanup() {
  pg_psql -d postgres -c "DROP DATABASE IF EXISTS \"${TMP_DB}\"" >/dev/null 2>&1 || \
    log "WARNING: could not drop temporary database ${TMP_DB}; drop it manually." >&2
}
trap cleanup EXIT

pg_psql -d postgres -c "CREATE DATABASE \"${TMP_DB}\"" >/dev/null || fail "could not create temporary database"
RESTORE_ERR="$(mktemp)"
if ! gunzip -c "${BACKUP_FILE}" | pg_psql -d "${TMP_DB}" >/dev/null 2>"${RESTORE_ERR}"; then
  first_error="$(grep -m1 -i 'error' "${RESTORE_ERR}" || head -n 1 "${RESTORE_ERR}")"
  rm -f "${RESTORE_ERR}"
  fail "restore into temporary database failed: ${first_error}"
fi
rm -f "${RESTORE_ERR}"

# 3) 테이블별 행 수 ("테이블=행수" 한 줄씩)
COUNT_SQL="SELECT table_name || '=' || (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from %I.%I', table_schema, table_name), false, true, '')))[1]::text FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name"
RESTORED_COUNTS="$(pg_psql -d "${TMP_DB}" -At -c "${COUNT_SQL}")" || fail "could not read restored tables"
LIVE_COUNTS="$(pg_psql -d "${POSTGRES_DB}" -At -c "${COUNT_SQL}" 2>/dev/null || true)"

count_of() { # $1=목록 $2=테이블 → 행 수(없으면 빈 문자열)
  printf '%s\n' "$1" | awk -F= -v t="$2" '$1 == t { print $2; exit }'
}

[ -n "${RESTORED_COUNTS}" ] || fail "restored database has no tables"

# 4) 필수 테이블 확인
for table in ${REQUIRED_TABLES}; do
  restored="$(count_of "${RESTORED_COUNTS}" "${table}")"
  [ -n "${restored}" ] || fail "required table '${table}' is missing from the backup"
  live="$(count_of "${LIVE_COUNTS}" "${table}")"
  if [ "${restored}" = "0" ] && [ -n "${live}" ] && [ "${live}" != "0" ]; then
    fail "required table '${table}' is empty in the backup but has ${live} rows in the live database"
  fi
done

# 운영에는 있는데 백업에 없는 테이블은 경고만 (백업 이후 마이그레이션일 수 있음)
while IFS='=' read -r table _; do
  [ -n "${table}" ] || continue
  [ -n "$(count_of "${RESTORED_COUNTS}" "${table}")" ] || log "WARNING: table '${table}' exists in the live database but not in the backup."
done <<< "${LIVE_COUNTS}"

TABLE_COUNT="$(printf '%s\n' "${RESTORED_COUNTS}" | grep -c '=')"
ROW_TOTAL="$(printf '%s\n' "${RESTORED_COUNTS}" | awk -F= '{ s += $2 } END { print s + 0 }')"
SUMMARY=""
for table in ${REQUIRED_TABLES}; do
  SUMMARY="${SUMMARY} ${table}=$(count_of "${RESTORED_COUNTS}" "${table}")"
done
log "Backup verified by restore: $(basename "${BACKUP_FILE}") (${TABLE_COUNT} tables, ${ROW_TOTAL} rows;${SUMMARY})"
