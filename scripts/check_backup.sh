#!/usr/bin/env bash
# Phase 182: DB 백업이 실제로 만들어지고 있는지 VM 에서 확인한다 (.github/workflows/backup-check.yml 이 매일 실행).
# 아무것도 바꾸지 않는다. 출력은 공개 실행 기록에 남으므로 파일 이름·시간·크기만 적는다.
#
# 종료 코드: 0 = 정상(또는 이 VM 에 로컬 DB 가 없음), 1 = 고칠 문제 있음, 2 = VM 밖 복사만 설정되지 않음
# 환경 변수(테스트용): BACKUP_DIR, APP_DIR, OCI_BACKUP_PAR_FILE, MAX_BACKUP_AGE_HOURS(30), MAX_VERIFIED_AGE_DAYS(4)
set -uo pipefail

# 첫 인자: 앱 폴더 (비어 있으면 기본값)
APP_DIR="${APP_DIR:-${1:-$HOME/refrigerator_manger}}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/fridge_backups}"
PAR_FILE="${OCI_BACKUP_PAR_FILE:-$HOME/.config/fridge/oci_backup_par_url}"
MAX_AGE_HOURS="${MAX_BACKUP_AGE_HOURS:-30}"
MAX_VERIFIED_DAYS="${MAX_VERIFIED_AGE_DAYS:-4}"
ENV_FILE="$APP_DIR/server/.env"
NOW="$(date +%s)"
PROBLEMS=0

ok() { echo "OK: $*"; }
note() { echo "NOTE: $*"; }
problem() {
  echo "PROBLEM: $*"
  PROBLEMS=$((PROBLEMS + 1))
}
age_hours() { echo $(((NOW - $(stat -c %Y "$1")) / 3600)); }
newest() { find "$BACKUP_DIR" -maxdepth 1 -type f -name "$1" -printf '%T@ %p\n' 2>/dev/null | sort -n | tail -n 1 | cut -d' ' -f2-; }

profiles="$(grep -E '^[[:space:]]*COMPOSE_PROFILES=' "$ENV_FILE" 2>/dev/null | tail -n 1 | cut -d= -f2- | tr -d "\"' \r" || true)"
if [[ ",$profiles," != *",local-db,"* ]] && [ ! -f "$APP_DIR/server/local_dev.db" ]; then
  ok "this VM has no local database (COMPOSE_PROFILES without local-db); nothing to back up here."
  exit 0
fi

# 1) 타이머
if command -v systemctl >/dev/null 2>&1; then
  if [ "$(systemctl is-active fridge-db-backup.timer 2>/dev/null)" = "active" ]; then
    ok "the daily backup timer is active."
  else
    problem "the daily backup timer (fridge-db-backup.timer) is not active; backups are not scheduled."
  fi
fi

# 2) 가장 최근 백업
latest="$(newest 'fridge_*.gz')"
if [ -z "$latest" ]; then
  problem "no backup file exists in the backup folder."
else
  hours="$(age_hours "$latest")"
  size="$(stat -c %s "$latest")"
  if [ "$hours" -gt "$MAX_AGE_HOURS" ]; then
    problem "the newest backup (${latest##*/}) is ${hours} hours old (limit ${MAX_AGE_HOURS})."
  elif [ "$size" -lt 100 ] || ! gzip -t "$latest" 2>/dev/null; then
    problem "the newest backup (${latest##*/}, ${size} bytes) is empty or damaged."
  else
    ok "newest backup ${latest##*/}: ${hours} hours old, ${size} bytes."
  fi
fi

# 3) 복원 검증 (PostgreSQL 백업만 검증한다)
verified="$(newest 'fridge_*.gz.verified')"
if [ -n "$verified" ]; then
  days=$(($(age_hours "$verified") / 24))
  if [ "$days" -gt "$MAX_VERIFIED_DAYS" ]; then
    problem "no backup has passed the restore check for ${days} days (limit ${MAX_VERIFIED_DAYS})."
  else
    ok "a backup passed the restore check within the last $((days + 1)) day(s)."
  fi
elif [ -n "$latest" ] && [[ "$latest" == *.sql.gz ]]; then
  note "no backup is marked as restore-checked yet."
fi

# 4) 디스크
free_mb="$(df -Pm "$BACKUP_DIR" 2>/dev/null | awk 'NR==2 {print $4}')"
if [ -n "${free_mb:-}" ]; then
  if [ "$free_mb" -lt 300 ]; then
    problem "only ${free_mb} MB is free where backups are stored."
  else
    ok "${free_mb} MB free where backups are stored."
  fi
fi

# 5) VM 밖 복사
REMOTE_MISSING=0
if [ ! -s "$PAR_FILE" ]; then
  REMOTE_MISSING=1
  echo "REMOTE: the off-VM copy is NOT set up. If this VM or its disk is lost, every backup is lost with it."
  echo "REMOTE: set it up with the workflow 'Set up OCI Object Storage DB Backup' (docs/04-guides/01-backend-setup.md 6.7)."
else
  uploaded="$(grep -h 'Uploaded to OCI Object Storage' "$BACKUP_DIR/backup.log" 2>/dev/null | tail -n 1 || true)"
  stamp="$(printf '%s' "$uploaded" | sed -nE 's/^\[([0-9-]+ [0-9:]+) UTC\].*/\1/p')"
  upload_time="$(date -u -d "$stamp UTC" +%s 2>/dev/null || true)"
  if [ -z "$stamp" ] || [ -z "$upload_time" ]; then
    problem "the off-VM copy is set up, but the backup log shows no successful upload."
  elif [ $(((NOW - upload_time) / 3600)) -gt "$MAX_AGE_HOURS" ]; then
    problem "the last successful off-VM upload was $(((NOW - upload_time) / 3600)) hours ago (limit ${MAX_AGE_HOURS})."
  else
    ok "last off-VM upload $(((NOW - upload_time) / 3600)) hours ago."
  fi
fi

if [ "$PROBLEMS" -gt 0 ]; then
  echo "RESULT: ${PROBLEMS} problem(s)."
  exit 1
fi
if [ "$REMOTE_MISSING" = 1 ]; then
  echo "RESULT: local backups are fine, but there is no off-VM copy."
  exit 2
fi
echo "RESULT: backups are healthy."
