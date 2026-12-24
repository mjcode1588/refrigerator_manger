#!/usr/bin/env bash
# Phase 180: 인터넷 요청을 직접 받는 Caddy 를 같은 태그(compose 의 caddy:2-alpine)의 최신 이미지로 갱신한다.
# 배포가 성공한 뒤 VM 에서 실행된다. 새 이미지로 띄운 뒤 Caddy 를 거친 API 응답을 확인하고, 안 되면 이전
# 이미지로 되돌린다. 갱신하지 못해도 배포는 성공이므로 경고만 남기고 항상 0 으로 끝난다.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="${CADDY_COMPOSE_FILE:-$ROOT/server/compose.prod.yml}"
ENV_FILE="$(dirname "$COMPOSE_FILE")/.env"
TRIES="${CADDY_HEALTH_TRIES:-15}"

warn() { echo "::warning::$*" >&2; }
compose() { docker compose -f "$COMPOSE_FILE" "$@" </dev/null; }

SITE="$(grep -E '^[[:space:]]*SITE_ADDRESS=' "$ENV_FILE" 2>/dev/null | tail -n 1 | cut -d= -f2- | tr -d "\"'\r" || true)"
SITE="${SITE%%[, ]*}"
# 응답 본문까지 본다: Caddy 는 맞는 사이트가 없는 요청에도 빈 200 을 돌려준다
responds() {
  local scheme=https port=443 host="${SITE:-:80}" body
  case "$host" in
    :*) body="$(curl -fsS --noproxy '*' -m 5 http://127.0.0.1/api/v1/health 2>/dev/null)" ;;
    *)
      case "$host" in http://*) scheme=http port=80 ;; esac
      host="${host#*://}"
      host="${host%%[:/]*}"
      body="$(curl -fsS --noproxy '*' -m 5 --resolve "$host:$port:127.0.0.1" "$scheme://$host/api/v1/health" 2>/dev/null)"
      ;;
  esac
  case "$body" in *'"status"'*) return 0 ;; *) return 1 ;; esac
}
wait_until_responds() {
  local _
  for _ in $(seq 1 "$TRIES"); do
    responds && return 0
    sleep 2
  done
  return 1
}

# Phase 205: 배포가 Caddy 를 다시 시작한 뒤 응답만 확인할 때 쓴다(이미지는 건드리지 않음)
if [ "${1:-}" = "--check-only" ]; then
  wait_until_responds
  exit $?
fi

IMAGE="$(compose config --images caddy 2>/dev/null | grep -E '^caddy:' | head -n 1)"
CID="$(compose ps -q caddy 2>/dev/null | head -n 1)"
OLD_ID="$(docker inspect -f '{{.Image}}' "${CID:-none}" 2>/dev/null)"
if [ -z "$IMAGE" ] || [ -z "$OLD_ID" ]; then
  warn "caddy is not running; skipped its image update."
  exit 0
fi
# 지금 응답하지 않으면 갱신이 잘됐는지 판단할 수 없으므로 건드리지 않는다
if ! wait_until_responds; then
  warn "the API does not answer through caddy; skipped its image update."
  exit 0
fi
if ! timeout 180 docker pull -q "$IMAGE" </dev/null >/dev/null 2>&1; then
  warn "could not pull $IMAGE; caddy keeps its current version."
  exit 0
fi
if [ "$(docker image inspect -f '{{.Id}}' "$IMAGE" 2>/dev/null)" = "$OLD_ID" ]; then
  echo "caddy is already up to date."
  exit 0
fi
docker tag "$OLD_ID" caddy:previous
if ! compose run -T --rm --no-deps caddy caddy validate --config /etc/caddy/Caddyfile >/dev/null 2>&1; then
  docker tag "$OLD_ID" "$IMAGE"
  warn "the new caddy image rejects server/Caddyfile; caddy keeps its current version."
  exit 0
fi
if compose up -d --no-build --no-deps caddy >/dev/null 2>&1 && wait_until_responds; then
  echo "caddy updated: $(compose exec -T caddy caddy version 2>/dev/null | cut -d' ' -f1)"
  exit 0
fi
docker tag "$OLD_ID" "$IMAGE"
compose up -d --no-build --no-deps --force-recreate caddy >/dev/null 2>&1
if wait_until_responds; then
  warn "the new caddy image did not serve the API; went back to the previous image."
else
  echo "::error::caddy does not serve the API after going back to the previous image; check it on the VM." >&2
fi
exit 0
