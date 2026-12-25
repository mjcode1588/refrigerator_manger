#!/usr/bin/env bash
# Phase 182: DB 백업이 실제로 만들어지고 있는지 VM 에서 확인한다 (.github/workflows/backup-check.yml 이 매일 실행).
# 아무것도 바꾸지 않는다. 출력은 공개 실행 기록에 남으므로 파일 이름·시간·크기만 적는다.
#
# 종료 코드: 0 = 정상(또는 이 VM 에 로컬 DB 가 없음), 1 = 고칠 문제 있음, 12 = VM 밖 복사만 설정되지 않음
#   (2 는 bash 자체의 문법·사용법 오류와 겹쳐 쓰지 않는다)
# 환경 변수(테스트용): BACKUP_DIR, APP_DIR, OCI_BACKUP_PAR_FILE, MAX_BACKUP_AGE_HOURS(25), MAX_VERIFIED_AGE_DAYS(4)
set -uo pipefail

# 첫 인자: 앱 폴더 (비어 있으면 기본값)
APP_DIR="${APP_DIR:-${1:-$HOME/refrigerator_manger}}"
# 백업 폴더와 PAR 파일은 백업 서비스 사용자의 홈에 있다 (접속한 사용자와 다를 수 있음)
SVC_HOME="$HOME"
SVC_USER="$(systemctl show -p User --value fridge-db-backup.service 2>/dev/null || true)"
if [ -n "$SVC_USER" ] && [ "$SVC_USER" != "$(id -un)" ]; then
  SVC_HOME="$(getent passwd "$SVC_USER" | cut -d: -f6)"
  SVC_HOME="${SVC_HOME:-$HOME}"
fi
BACKUP_DIR="${BACKUP_DIR:-$SVC_HOME/fridge_backups}"
PAR_FILE="${OCI_BACKUP_PAR_FILE:-$SVC_HOME/.config/fridge/oci_backup_par_url}"
# 백업은 18:30 UTC, 확인은 20:17 UTC: 어젯밤 백업이 빠졌다면 가장 최근 파일은 25시간 47분쯤 전 것이고
# 시간 단위로 내리면 25 다. 그래서 한도 "이상"이면 문제로 본다(Phase 205, 정상이면 2~수 시간).
MAX_AGE_HOURS="${MAX_BACKUP_AGE_HOURS:-25}"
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
# 배포 전 백업(*_predeploy*)은 매일 백업이 도는지와 무관하므로 세지 않는다
newest() { find "$BACKUP_DIR" -maxdepth 1 -type f -name "$1" ! -name '*_predeploy*' -printf '%T@ %p\n' 2>/dev/null | sort -n | tail -n 1 | cut -d' ' -f2-; }

# 설정을 읽지 못하면 "로컬 DB 없음"으로 잘못 넘어가지 않게 문제로 알린다
if [ ! -r "$ENV_FILE" ]; then
  echo "PROBLEM: cannot read server/.env in the app folder; the app folder setting (OCI_APP_DIR) may be wrong."
  echo "RESULT: 1 problem(s)."
  exit 1
fi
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
  # 타이머는 서비스가 실패해도 active 로 남는다
  if [ "$(systemctl is-failed fridge-db-backup.service 2>/dev/null)" = "failed" ]; then
    problem "the last backup run failed (backup, off-VM upload or restore check); see backup.log on the VM."
  fi
fi

if [ ! -r "$BACKUP_DIR" ] && [ -e "$SVC_HOME" ] && [ "$SVC_HOME" != "$HOME" ]; then
  problem "cannot read the backup folder of user ${SVC_USER}; run this check as that user."
fi

# 2) 가장 최근 백업
latest="$(newest 'fridge_*.gz')"
if [ -z "$latest" ]; then
  problem "no backup file exists in the backup folder."
else
  hours="$(age_hours "$latest")"
  size="$(stat -c %s "$latest")"
  if [ "$hours" -ge "$MAX_AGE_HOURS" ]; then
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
  # Phase 207: 사진 묶음(media/) 업로드 줄은 세지 않는다 (DB 업로드가 실패한 날을 가리지 않게)
  uploaded="$(grep -h 'Uploaded to OCI Object Storage' "$BACKUP_DIR/backup.log" 2>/dev/null | grep -v 'Object Storage: media/' | tail -n 1 || true)"
  stamp="$(printf '%s' "$uploaded" | sed -nE 's/^\[([0-9-]+ [0-9:]+) UTC\].*/\1/p')"
  upload_time="$(date -u -d "$stamp UTC" +%s 2>/dev/null || true)"
  if [ -z "$stamp" ] || [ -z "$upload_time" ]; then
    problem "the off-VM copy is set up, but the backup log shows no successful upload."
  elif [ $(((NOW - upload_time) / 3600)) -ge "$MAX_AGE_HOURS" ]; then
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
  exit 12
fi
echo "RESULT: backups are healthy."
