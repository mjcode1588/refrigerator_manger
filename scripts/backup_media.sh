#!/usr/bin/env bash
# Phase 207: 올린 품목 사진(media_data 볼륨, api 컨테이너의 /app/data/media)을 묶어 백업한다.
# DB 백업(pg_dump)만으로는 VM 을 잃었을 때 사진을 복구할 수 없다. backup_db.sh 가 매일 백업 뒤에 호출한다.
#   - 사진이 지난번과 같으면(파일 이름·크기·수정 시각) 새로 만들지 않는다 → 원격 저장소에 같은 묶음이 매일 쌓이지 않는다.
#     단, MEDIA_REFRESH_DAYS(기본 7)일이 지나면 그대로여도 다시 만들어 올린다: 원격의 media/ 는 30일 뒤 지워지므로
#     (oci_backup_setup.py 수명 주기 규칙) 오래 바뀌지 않은 사진의 유일한 원격 복사본이 사라지지 않게 한다.
#   - 파일 이름은 media_<UTC 시각>.tar.gz. DB 백업(fridge_*.gz)의 보관·검증·점검 규칙과 섞이지 않게 다른 이름을 쓴다.
#   - 로컬에는 최근 MEDIA_KEEP(기본 2)개만 남긴다. 원격 복사는 upload_backup_oci.sh 의 media/ 접두사.
# 복원: 6.14 (docs/04-guides/01-backend-setup.md)
#
# 종료 코드: 0 = 백업함 / 바뀐 것 없음 / 사진 없음 / api 컨테이너 없음(경고), 1 = 묶기·원격 복사 실패
set -euo pipefail

APP_DIR="${APP_DIR:-$(cd "$(dirname "$0")/.." && pwd)}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/fridge_backups}"
COMPOSE_FILE="${APP_DIR}/server/compose.prod.yml"
MEDIA_PATH="${MEDIA_PATH:-/app/data/media}"
MEDIA_KEEP="${MEDIA_KEEP:-2}"
MEDIA_REFRESH_DAYS="${MEDIA_REFRESH_DAYS:-7}"
SIG_FILE="${BACKUP_DIR}/media.signature"
TIMESTAMP="$(date -u '+%Y%m%d_%H%M%S')"

log() { echo "[$(date -u '+%F %T UTC')] $*"; }
in_api() { docker compose -f "${COMPOSE_FILE}" exec -T api "$@" </dev/null; }

mkdir -p "${BACKUP_DIR}"
chmod 700 "${BACKUP_DIR}"

TMP_FILE=""
trap '[ -n "${TMP_FILE}" ] && rm -f "${TMP_FILE}"' EXIT
find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'media_*.tar.gz.tmp' -mmin +1440 -delete

services="$(docker compose -f "${COMPOSE_FILE}" ps --status running --services 2>/dev/null || true)"
if [[ $'\n'"${services}"$'\n' != *$'\napi\n'* ]]; then
  log "WARNING: the api container is not running; media backup skipped."
  exit 0
fi

# 파일 목록(이름·크기·수정 시각)의 요약. 사진이 하나도 없으면 빈 목록
# Phase 210: 컨테이너 안에서는 find 만 돌리고 정렬은 여기서 한다(안쪽 파이프는 find 실패를 가린다).
# 읽지 못하면 "사진 없음"으로 넘어가지 않고 실패로 끝낸다.
if ! listing="$(in_api sh -c 'cd "$1" && find . -type f -printf "%p %s %T@\n"' _ "${MEDIA_PATH}")"; then
  log "ERROR: could not list the media files in the api container; no media backup was created."
  exit 1
fi
listing="$(printf '%s' "${listing}" | LC_ALL=C sort)"
if [ -z "${listing}" ]; then
  log "No media files; media backup skipped."
  exit 0
fi
count="$(printf '%s\n' "${listing}" | wc -l)"
signature="$(printf '%s\n' "${listing}" | sha256sum | cut -d' ' -f1)"
latest="$(find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'media_*.tar.gz' | LC_ALL=C sort | tail -n 1)"
fresh="$(find "${SIG_FILE}" -mtime "-${MEDIA_REFRESH_DAYS}" 2>/dev/null || true)"
if [ -n "${latest}" ] && [ -n "${fresh}" ] && [ "$(cat "${SIG_FILE}")" = "${signature}" ]; then
  log "Media unchanged (${count} files); keeping ${latest##*/}."
  exit 0
fi

OUT_FILE="${BACKUP_DIR}/media_${TIMESTAMP}.tar.gz"
TMP_FILE="${OUT_FILE}.tmp"
if ! ( umask 077; in_api tar -czf - -C "${MEDIA_PATH}" . > "${TMP_FILE}" ); then
  log "ERROR: packing the media files failed; no media backup was created."
  exit 1
fi
# 묶음이 읽히는지, 파일 수가 맞는지 확인한 뒤에 자리를 잡는다
packed="$(tar -tzf "${TMP_FILE}" | grep -vc '/$' || true)"
if [ "${packed}" -lt "${count}" ]; then
  log "ERROR: media archive has ${packed} files, expected ${count}; not kept."
  exit 1
fi
mv -f "${TMP_FILE}" "${OUT_FILE}"
TMP_FILE=""
chmod 600 "${OUT_FILE}"
log "Media backup created: ${OUT_FILE} (${count} files, $(stat -c %s "${OUT_FILE}") bytes)"

# 원격 복사가 실패하면 요약을 남기지 않아 다음 실행이 다시 만든다(다시 올린다)
if [ "${UPLOAD_BACKUP:-1}" != "0" ]; then
  if ! "${APP_DIR}/scripts/upload_backup_oci.sh" "${OUT_FILE}" "media/"; then
    exit 1
  fi
fi
( umask 077; printf '%s\n' "${signature}" > "${SIG_FILE}" )

# 최근 MEDIA_KEEP 개만 남긴다 (이름이 UTC 시각이라 이름순 = 시간순)
find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'media_*.tar.gz' | LC_ALL=C sort | head -n "-${MEDIA_KEEP}" \
  | while IFS= read -r old; do rm -f "${old}"; done
