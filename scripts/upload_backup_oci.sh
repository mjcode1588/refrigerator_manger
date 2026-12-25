#!/usr/bin/env bash
# DB 백업 파일 1개를 OCI Object Storage 로 복사 (Phase 40, VM 밖 원격 백업).
#
# 인증은 버킷 단위 "쓰기 전용" 사전 인증 요청(PAR) URL 하나만 씁니다.
#   - VM 에 OCI SDK·CLI·API 키가 필요 없고, curl 만 사용
#   - Phase 238: PAR 이 유출되면 객체를 읽거나 목록을 볼 수는 없지만, 새 객체를 올리거나
#     이름을 아는 객체를 같은 이름으로 덮어쓸 수 있다(쓰기 전용 = 덮어쓰기 포함).
#     그래서 버킷의 객체 버전 관리를 켜 둔다(scripts/oci_backup_setup.py): 덮어써도 이전 내용이
#     "이전 버전"으로 남고, PAR 로는 이전 버전을 읽거나 지울 수 없다. 이전 버전은 30일 뒤 지워진다.
#     콘솔에서 직접 만든 버킷(OCI_BACKUP_PAR_URL 방식)은 Object Versioning 을 직접 켜야 한다.
# PAR URL 은 저장소 밖 파일(기본 ~/.config/fridge/oci_backup_par_url, 권한 600)에 둡니다.
#   형식: https://objectstorage.<region>.oraclecloud.com/p/<token>/n/<namespace>/b/<bucket>/o/
#
# 사용법: upload_backup_oci.sh <백업 파일> [객체 이름 접두사]
# 종료 코드: 0 = 업로드 성공 또는 PAR 미설정(건너뜀), 1 = 업로드 실패, 2 = 사용법 오류
# 절차: docs/04-guides/01-backend-setup.md 6.7

set -euo pipefail

FILE="${1:-}"
PREFIX="${2:-${OCI_BACKUP_PREFIX:-db/}}"
PAR_FILE="${OCI_BACKUP_PAR_FILE:-$HOME/.config/fridge/oci_backup_par_url}"
MAX_ATTEMPTS="${OCI_BACKUP_MAX_ATTEMPTS:-4}"
CURL_BIN="${CURL_BIN:-curl}"

log() { echo "[$(date -u '+%F %T UTC')] $*"; }

if [ -z "${FILE}" ] || [ ! -f "${FILE}" ]; then
  echo "usage: $0 <backup-file> [object-prefix]" >&2
  exit 2
fi

PAR_URL="${OCI_BACKUP_PAR_URL:-}"
if [ -z "${PAR_URL}" ] && [ -f "${PAR_FILE}" ]; then
  PAR_URL="$(head -n 1 "${PAR_FILE}" | tr -d '[:space:]')"
fi
if [ -z "${PAR_URL}" ]; then
  log "OCI Object Storage PAR not configured (${PAR_FILE}); skipping remote copy."
  exit 0
fi
case "${PAR_URL}" in
  https://*/p/*/o/) ;;
  https://*/p/*/o) PAR_URL="${PAR_URL}/" ;;
  *)
    log "ERROR: PAR URL must be a bucket-level PAR ending in /o/ (https://objectstorage.<region>.oraclecloud.com/p/<token>/n/<ns>/b/<bucket>/o/)."
    exit 1
    ;;
esac

OBJECT="${PREFIX}$(basename "${FILE}")"
# 서버가 받은 내용을 검증하도록 Content-MD5 를 함께 보냄 (불일치 시 400)
MD5_B64="$(openssl dgst -md5 -binary "${FILE}" | base64)"
SIZE="$(stat -c %s "${FILE}")"

# Phase 103: PAR 주소(토큰 포함)를 curl 인자로 넘기면 같은 VM 의 다른 사용자가 `ps` 로 볼 수 있어
#            curl 설정(`-K -`)으로 표준 입력에 넘긴다. curl 오류는 버리지 않고 토큰을 가려 기록한다.
curl_config_escape() { # curl 설정 파일의 큰따옴표 문자열 안에서 \ 와 " 를 이스케이프
  local v="$1"
  v="${v//\\/\\\\}"
  v="${v//\"/\\\"}"
  printf '%s' "${v}"
}
redact_par() { # /p/<token>/ → /p/***/ , 여러 줄은 한 줄로
  sed -E 's#/p/[^/[:space:]]+/#/p/***/#g' | tr '\n' ' ' | sed -E 's/[[:space:]]+$//'
}
CURL_ERR="$(mktemp)"
trap 'rm -f "${CURL_ERR}"' EXIT
CURL_CONFIG="url = \"$(curl_config_escape "${PAR_URL}${OBJECT}")\""

attempt=1
while :; do
  code="$(printf '%s\n' "${CURL_CONFIG}" | "${CURL_BIN}" -K - -sS -o /dev/null -w '%{http_code}' --max-time 300 \
    -X PUT -T "${FILE}" \
    -H "Content-Type: application/gzip" \
    -H "Content-MD5: ${MD5_B64}" \
    2>"${CURL_ERR}" || true)"
  if [ "${code}" = "200" ]; then
    # 로그에 PAR 토큰을 남기지 않도록 객체 이름만 기록
    log "Uploaded to OCI Object Storage: ${OBJECT} (${SIZE} bytes)"
    exit 0
  fi
  if [ -s "${CURL_ERR}" ]; then
    log "curl error (attempt ${attempt}): $(redact_par < "${CURL_ERR}")"
  fi
  if [ "${attempt}" -ge "${MAX_ATTEMPTS}" ]; then
    log "ERROR: OCI Object Storage upload failed after ${attempt} attempts (last HTTP ${code:-none}): ${OBJECT}"
    exit 1
  fi
  log "Upload attempt ${attempt} failed (HTTP ${code:-none}); retrying..."
  sleep $(( attempt * attempt * ${OCI_BACKUP_RETRY_BASE_SECONDS:-5} ))
  attempt=$(( attempt + 1 ))
done
