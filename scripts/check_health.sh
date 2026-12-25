#!/usr/bin/env bash
# Phase 233: 배포와 배포 사이에 서비스가 살아 있는지 VM 에서 확인한다 (.github/workflows/backup-check.yml 이 매일 실행).
# 아무것도 바꾸지 않는다. 출력은 공개 실행 기록에 남으므로 서비스 이름·호스트 이름·숫자만 적는다
# (server/.env 의 다른 값은 읽지도 출력하지도 않는다).
#
# 확인하는 것:
#   1) 컨테이너: api·caddy 가 실행 중인지 (postgres 는 COMPOSE_PROFILES 에 local-db 가 있을 때만 필수,
#      ai-worker·ampere-watcher 는 없어도 NOTE 만 남긴다)
#   2) Caddy 를 거친 API 응답: scripts/update_caddy.sh --check-only 를 그대로 쓴다 (같은 로직을 두 번 만들지 않음)
#   3) TLS 인증서 남은 기간 (SITE_ADDRESS 가 도메인일 때만. :80·http 사이트나 openssl 이 없으면 건너뜀)
#   4) 루트 파일시스템 여유 공간 (check_backup.sh 는 백업 폴더 300MB 만 본다)
#
# 종료 코드: 0 = 정상, 1 = 고칠 문제 있음
# 워크플로는 이 파일을 ssh 표준 입력으로 보내므로(bash -s) 안에서 부르는 명령은 모두 </dev/null 로 표준 입력을 막는다.
# 환경 변수(테스트·조정용): APP_DIR, HEALTH_TRIES(5), CERT_MIN_DAYS(14), MIN_FREE_MB(2048)
set -uo pipefail

# 첫 인자: 앱 폴더 (비어 있으면 기본값)
APP_DIR="${APP_DIR:-${1:-$HOME/refrigerator_manger}}"
COMPOSE_FILE="$APP_DIR/server/compose.prod.yml"
ENV_FILE="$APP_DIR/server/.env"
CADDY_SCRIPT="$APP_DIR/scripts/update_caddy.sh"
TRIES="${HEALTH_TRIES:-5}"
CERT_MIN_DAYS="${CERT_MIN_DAYS:-14}"
MIN_FREE_MB="${MIN_FREE_MB:-2048}"
NOW="$(date +%s)"
PROBLEMS=0

ok() { echo "OK: $*"; }
note() { echo "NOTE: $*"; }
problem() {
  echo "PROBLEM: $*"
  PROBLEMS=$((PROBLEMS + 1))
}
# server/.env 에서 한 항목만 읽는다 (파일 전체를 source 하지 않는다)
env_value() { grep -E "^[[:space:]]*$1=" "$ENV_FILE" 2>/dev/null | tail -n 1 | cut -d= -f2- | tr -d "\"'\r" || true; }

if [ ! -r "$ENV_FILE" ] || [ ! -r "$COMPOSE_FILE" ]; then
  echo "PROBLEM: cannot read server/.env or server/compose.prod.yml in the app folder; the app folder setting (OCI_APP_DIR) may be wrong."
  echo "RESULT: 1 problem(s)."
  exit 1
fi

# 1) 컨테이너
profiles="$(env_value COMPOSE_PROFILES | tr -d ' ')"
REQUIRED=(api caddy)
OPTIONAL=(ampere-watcher)
if [[ ",$profiles," == *",local-db,"* ]]; then REQUIRED+=(postgres); fi
if [[ ",$profiles," == *",py-ai,"* ]]; then OPTIONAL+=(ai-worker); fi

if ! command -v docker >/dev/null 2>&1; then
  problem "docker is not available to this user; cannot check the containers."
elif ! running="$(docker compose -f "$COMPOSE_FILE" ps --services --status running </dev/null 2>/dev/null)"; then
  problem "docker compose could not list the containers."
else
  is_running() { printf '%s\n' "$running" | grep -qx "$1"; }
  for svc in "${REQUIRED[@]}"; do
    if is_running "$svc"; then
      ok "the $svc container is running."
    else
      problem "the $svc container is not running."
    fi
  done
  for svc in "${OPTIONAL[@]}"; do
    if is_running "$svc"; then
      ok "the $svc container is running."
    else
      note "the optional $svc container is not running."
    fi
  done
fi

# 2) Caddy 를 거친 API 응답
# --check-only 를 모르는 예전 update_caddy.sh 는 Caddy 이미지를 갱신해 버리므로 부르지 않는다
if [ ! -r "$CADDY_SCRIPT" ] || ! grep -q -- '--check-only' "$CADDY_SCRIPT"; then
  problem "scripts/update_caddy.sh (with --check-only) is missing in the app folder; cannot check the API through caddy."
elif CADDY_HEALTH_TRIES="$TRIES" bash "$CADDY_SCRIPT" --check-only </dev/null >/dev/null 2>&1; then
  ok "the API answers through caddy (/api/v1/health)."
else
  problem "the API does not answer through caddy (/api/v1/health, ${TRIES} tries)."
fi

# 3) TLS 인증서 (update_caddy.sh 와 같은 방식으로 첫 번째 사이트 주소만 본다)
site="$(env_value SITE_ADDRESS)"
site="${site%%[, ]*}"
host=""
case "$site" in
  "" | :* | http://*) ;;
  *)
    host="${site#*://}"
    host="${host%%[:/]*}"
    ;;
esac
# IP 주소·localhost 는 공인 인증서가 없다
if [[ "$host" =~ ^[0-9.]+$ ]] || [ "$host" = "localhost" ]; then host=""; fi
if [ -n "$host" ] && command -v openssl >/dev/null 2>&1; then
  end="$(timeout 20 openssl s_client -servername "$host" -connect 127.0.0.1:443 </dev/null 2>/dev/null |
    openssl x509 -noout -enddate 2>/dev/null | sed -n 's/^notAfter=//p')"
  end_time="$(date -u -d "$end" +%s 2>/dev/null || true)"
  if [ -z "$end" ] || [ -z "$end_time" ]; then
    problem "could not read the TLS certificate served for ${host}."
  else
    days=$(((end_time - NOW) / 86400))
    if [ "$end_time" -le "$NOW" ]; then
      problem "the TLS certificate for ${host} has expired."
    elif [ "$days" -le "$CERT_MIN_DAYS" ]; then
      problem "the TLS certificate for ${host} expires in ${days} day(s) (limit ${CERT_MIN_DAYS}); caddy is not renewing it."
    else
      ok "the TLS certificate for ${host} is valid for ${days} more days."
    fi
  fi
fi

# 4) 디스크
free_mb="$(df -Pm / 2>/dev/null | awk 'NR==2 {print $4}')"
if [ -n "${free_mb:-}" ]; then
  if [ "$free_mb" -lt "$MIN_FREE_MB" ]; then
    problem "only ${free_mb} MB is free on the root filesystem (limit ${MIN_FREE_MB})."
  else
    ok "${free_mb} MB free on the root filesystem."
  fi
fi

if [ "$PROBLEMS" -gt 0 ]; then
  echo "RESULT: ${PROBLEMS} problem(s)."
  exit 1
fi
echo "RESULT: the service is healthy."
