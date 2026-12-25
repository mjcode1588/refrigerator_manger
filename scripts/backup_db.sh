#!/usr/bin/env bash
# OCI VM 일일 DB 자동 백업 + 로테이션 + OCI Object Storage 원격 복사 스크립트
# 실행: systemd 타이머 scripts/systemd/fridge-db-backup.{service,timer} (매일 03:30 KST)
# 원격 복사: scripts/upload_backup_oci.sh (PAR 설정 시), 복원 검증: scripts/verify_backup.sh
# 절차: docs/04-guides/01-backend-setup.md 6.6·6.7·6.8
#
# 종료 코드 (Phase 57)
#   0  백업 생성(·원격 복사·복원 검증) 성공, 또는 이 VM 에 로컬 DB 가 없음(COMPOSE_PROFILES 에 local-db 없고 SQLite 파일도 없음)
#   1  백업 실패, server/.env 의 COMPOSE_PROFILES 에 local-db 가 있는데 postgres 컨테이너가 꺼져 있음,
#      원격 복사 실패, 복원 검증 실패
#
# 환경 변수 (Phase 74)
#   BACKUP_TAG=_predeploy  파일 이름 끝에 붙일 표시 (영문·숫자·_·- 만). 배포 전 백업 구분용
#   UPLOAD_BACKUP=0        원격 복사 생략,  VERIFY_BACKUP=0  복원 검증 생략
# 복원 검증에 성공한 백업 옆에는 <파일>.verified 표시를 남기고, 보관 기간이 지나도 가장 최근에 검증된 백업 1개는 지우지 않는다.

set -euo pipefail

APP_DIR="${APP_DIR:-$(cd "$(dirname "$0")/.." && pwd)}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/fridge_backups}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"
COMPOSE_FILE="${APP_DIR}/server/compose.prod.yml"
ENV_FILE="${APP_DIR}/server/.env"
TIMESTAMP="$(date -u '+%Y%m%d_%H%M%S')"
BACKUP_TAG="${BACKUP_TAG:-}"
if [[ ! "${BACKUP_TAG}" =~ ^[A-Za-z0-9_-]*$ ]]; then
  echo "[$(date -u '+%F %T UTC')] ERROR: BACKUP_TAG may contain only letters, digits, '_' and '-'." >&2
  exit 1
fi

mkdir -p "${BACKUP_DIR}"
chmod 700 "${BACKUP_DIR}"

# Phase 57: 덤프 도중 실패(pg_dump 오류·디스크 부족·중단)해도 *.gz.tmp 를 남기지 않는다.
TMP_FILE=""
cleanup_tmp() {
  if [ -n "${TMP_FILE}" ]; then
    rm -f "${TMP_FILE}"
  fi
}
trap cleanup_tmp EXIT

# 예전 실행(강제 종료 등)이 남긴 하루 넘은 임시 파일 정리
find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'fridge_*.gz.tmp' -mmin +1440 -delete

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

# 실행 중인 compose 서비스 목록에 postgres 가 있는지 (파이프 + grep -q 의 SIGPIPE 경합을 피하려고 출력을 먼저 받는다)
postgres_running() {
  command -v docker >/dev/null 2>&1 || return 1
  local services
  services="$(docker compose -f "${COMPOSE_FILE}" ps --status running --services 2>/dev/null || true)"
  [[ $'\n'"${services}"$'\n' == *$'\npostgres\n'* ]]
}

# server/.env(또는 환경 변수)의 COMPOSE_PROFILES 에 해당 프로필이 있는지
profile_enabled() {
  local profiles="${COMPOSE_PROFILES:-$(read_env_value COMPOSE_PROFILES "")}"
  # pipefail 에서 `... | grep -q` 는 grep 이 먼저 끝나면 앞 명령이 SIGPIPE 로 실패해 거짓이 될 수 있어 파이프 없이 비교한다
  profiles="$(printf '%s' "${profiles}" | tr -d "\"' \r")"
  [[ ",${profiles}," == *",$1,"* ]]
}

# Phase 207: 올린 사진(media_data 볼륨)도 백업한다. 배포 전 백업(BACKUP_TAG)에서는 하지 않고,
# MEDIA_BACKUP=0 이면 건너뛴다. 실패해도 DB 백업은 그대로이고, 종료 코드 1로 서비스 실패만 표시한다.
# Phase 210: 로컬 DB 가 없는 VM(외부 DB)이나 postgres 가 꺼진 날에도 사진은 백업한다.
MEDIA_STATUS=0
run_media_backup() {
  if [ -z "${BACKUP_TAG}" ] && [ "${MEDIA_BACKUP:-1}" != "0" ] && [ -x "${APP_DIR}/scripts/backup_media.sh" ]; then
    "${APP_DIR}/scripts/backup_media.sh"
  fi
}

# 1) Docker PostgreSQL 컨테이너가 기동 중인 경우 pg_dump 수행
if command -v docker >/dev/null 2>&1 && postgres_running; then
  OUT_FILE="${BACKUP_DIR}/fridge_pg_${TIMESTAMP}${BACKUP_TAG}.sql.gz"
  TMP_FILE="${OUT_FILE}.tmp"
  docker compose -f "${COMPOSE_FILE}" exec -T postgres \
    pg_dump -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" --clean --if-exists \
    | gzip -9 > "${TMP_FILE}"
  mv -f "${TMP_FILE}" "${OUT_FILE}"
  TMP_FILE=""
  chmod 600 "${OUT_FILE}"
  echo "[$(date -u '+%F %T UTC')] PostgreSQL backup created: ${OUT_FILE}"
elif profile_enabled local-db; then
  # Phase 57: 로컬 PostgreSQL 을 쓰도록 설정됐는데 컨테이너가 꺼져 있으면 백업이 없는 것이므로 실패로 표시
  echo "[$(date -u '+%F %T UTC')] ERROR: COMPOSE_PROFILES includes local-db but the postgres container is not running; no backup was created." >&2
  run_media_backup || true
  exit 1
elif [ -f "${APP_DIR}/server/local_dev.db" ]; then
  # 2) SQLite 로컬 파일 폴백
  OUT_FILE="${BACKUP_DIR}/fridge_sqlite_${TIMESTAMP}${BACKUP_TAG}.db.gz"
  TMP_FILE="${OUT_FILE}.tmp"
  gzip -9 -c "${APP_DIR}/server/local_dev.db" > "${TMP_FILE}"
  mv -f "${TMP_FILE}" "${OUT_FILE}"
  TMP_FILE=""
  chmod 600 "${OUT_FILE}"
  echo "[$(date -u '+%F %T UTC')] SQLite backup created: ${OUT_FILE}"
else
  # 외부 DB(Supabase 등)만 쓰는 VM: 로컬에서 백업할 대상이 없음
  echo "[$(date -u '+%F %T UTC')] No local PostgreSQL (COMPOSE_PROFILES without local-db) or SQLite file; skipping backup."
  run_media_backup || exit 1
  exit 0
fi

# 지정 보관 기간(기본 14일) 경과 백업 삭제.
# Phase 74: 복원 검증이 계속 실패해도 검증된 백업이 모두 사라지지 않도록 가장 최근에 검증된 백업 1개는 남긴다.
# (파일 이름이 UTC 시각으로 시작하므로 이름순 마지막이 가장 최근)
KEEP_VERIFIED=""
while IFS= read -r marker; do
  if [ -f "${marker%.verified}" ]; then
    KEEP_VERIFIED="${marker%.verified}"
  fi
done < <(find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'fridge_*.gz.verified' | sort)
while IFS= read -r old; do
  if [ "${old}" != "${KEEP_VERIFIED}" ]; then
    rm -f "${old}" "${old}.verified"
  fi
done < <(find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'fridge_*.gz' -mtime "+${RETENTION_DAYS}")
# 백업 파일이 없는 검증 표시 정리
while IFS= read -r marker; do
  [ -f "${marker%.verified}" ] || rm -f "${marker}"
done < <(find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'fridge_*.gz.verified')
echo "[$(date -u '+%F %T UTC')] Rotation complete (retention=${RETENTION_DAYS}d)."

# Phase 40: VM 밖 원격 복사 (OCI Object Storage, 쓰기 전용 PAR). PAR 미설정이면 건너뜀.
# 업로드가 실패해도 로컬 백업은 남기고, 종료 코드 1로 systemd 서비스 실패를 표시한다.
UPLOAD_STATUS=0
if [ "${UPLOAD_BACKUP:-1}" != "0" ]; then
  "${APP_DIR}/scripts/upload_backup_oci.sh" "${OUT_FILE}" || UPLOAD_STATUS=$?
fi

# Phase 45: 방금 만든 PostgreSQL 백업을 임시 DB에 복원해 보고 지운다 (VERIFY_BACKUP=0 이면 건너뜀).
# 원격 복사가 실패해도 검증은 하고, 둘 중 하나라도 실패하면 종료 코드 1.
# Phase 103: verify_backup.sh 종료 코드 0 = 검증됨(.verified 표시), 3 = 건너뜀(표시 없음, 백업은 실패로 보지 않음),
#            그 밖 = 검증 실패.
VERIFY_STATUS=0
if [ "${VERIFY_BACKUP:-1}" != "0" ] && [[ "${OUT_FILE}" == *.sql.gz ]]; then
  "${APP_DIR}/scripts/verify_backup.sh" "${OUT_FILE}" || VERIFY_STATUS=$?
  if [ "${VERIFY_STATUS}" -eq 0 ]; then
    touch "${OUT_FILE}.verified"
  elif [ "${VERIFY_STATUS}" -eq 3 ]; then
    echo "[$(date -u '+%F %T UTC')] Restore verification skipped; ${OUT_FILE##*/} is not marked as verified."
    VERIFY_STATUS=0
  fi
fi

run_media_backup || MEDIA_STATUS=$?

if [ "${UPLOAD_STATUS}" -ne 0 ] || [ "${VERIFY_STATUS}" -ne 0 ] || [ "${MEDIA_STATUS}" -ne 0 ]; then
  exit 1
fi
