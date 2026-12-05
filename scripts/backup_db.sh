#!/usr/bin/env bash
# OCI VM 일일 DB 자동 백업 + 로테이션 스크립트
# 사용 예 (crontab -e):
#   30 3 * * * /home/ubuntu/refrigerator_manger/scripts/backup_db.sh >> /home/ubuntu/fridge_backups/backup.log 2>&1

set -euo pipefail

APP_DIR="${APP_DIR:-$(cd "$(dirname "$0")/.." && pwd)}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/fridge_backups}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"
COMPOSE_FILE="${APP_DIR}/server/compose.prod.yml"
ENV_FILE="${APP_DIR}/server/.env"
TIMESTAMP="$(date -u '+%Y%m%d_%H%M%S')"

mkdir -p "${BACKUP_DIR}"
chmod 700 "${BACKUP_DIR}"

# .env 파일은 셸 스크립트로 실행(source)하지 않고 필요한 키만 안전하게 파싱
read_env_value() {
  local key="$1"
  local default_val="$2"
  if [ ! -f "${ENV_FILE}" ]; then
    printf '%s' "${default_val}"
    return
  fi
  local line
  line="$(grep -E "^[[:space:]]*${key}=" "${ENV_FILE}" | tail -n 1 || true)"
  if [ -z "${line}" ]; then
    printf '%s' "${default_val}"
    return
  fi
  local val="${line#*=}"
  val="${val%$'\r'}"
  # 양끝 따옴표 제거
  if [[ "${val}" =~ ^\"(.*)\"$ ]]; then
    val="${BASH_REMATCH[1]}"
  elif [[ "${val}" =~ ^\'(.*)\'$ ]]; then
    val="${BASH_REMATCH[1]}"
  fi
  printf '%s' "${val:-$default_val}"
}

POSTGRES_USER="${POSTGRES_USER:-$(read_env_value POSTGRES_USER fridge_user)}"
POSTGRES_DB="${POSTGRES_DB:-$(read_env_value POSTGRES_DB fridge)}"

# 1) Docker PostgreSQL 컨테이너가 기동 중인 경우 pg_dump 수행
if command -v docker >/dev/null 2>&1 && docker compose -f "${COMPOSE_FILE}" ps --status running --services 2>/dev/null | grep -qx "postgres"; then
  OUT_FILE="${BACKUP_DIR}/fridge_pg_${TIMESTAMP}.sql.gz"
  docker compose -f "${COMPOSE_FILE}" exec -T postgres \
    pg_dump -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" --clean --if-exists \
    | gzip -9 > "${OUT_FILE}.tmp"
  mv -f "${OUT_FILE}.tmp" "${OUT_FILE}"
  chmod 600 "${OUT_FILE}"
  echo "[$(date -u '+%F %T UTC')] PostgreSQL backup created: ${OUT_FILE}"
elif [ -f "${APP_DIR}/server/local_dev.db" ]; then
  # 2) SQLite 로컬 파일 폴백
  OUT_FILE="${BACKUP_DIR}/fridge_sqlite_${TIMESTAMP}.db.gz"
  gzip -9 -c "${APP_DIR}/server/local_dev.db" > "${OUT_FILE}.tmp"
  mv -f "${OUT_FILE}.tmp" "${OUT_FILE}"
  chmod 600 "${OUT_FILE}"
  echo "[$(date -u '+%F %T UTC')] SQLite backup created: ${OUT_FILE}"
else
  echo "[$(date -u '+%F %T UTC')] No local PostgreSQL container or SQLite file found; skipping backup."
  exit 0
fi

# 지정 보관 기간(기본 14일) 경과 백업 삭제
find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'fridge_*.gz' -mtime "+${RETENTION_DAYS}" -delete
echo "[$(date -u '+%F %T UTC')] Rotation complete (retention=${RETENTION_DAYS}d)."
