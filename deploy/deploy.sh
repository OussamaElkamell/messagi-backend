#!/usr/bin/env bash
# Deploys one image tag of the backend on this server, then waits for it to be healthy.
# If it doesn't become healthy, the previously deployed tag is put back and the script fails.
#
#   ./deploy/deploy.sh <tag>        (CI passes the commit SHA; "latest" also works)
#
# Run from anywhere; uses docker-compose.yml and .env from the repository root.
set -euo pipefail

TAG="${1:?usage: deploy/deploy.sh <image-tag>}"
cd "$(dirname "$0")/.."
export BACKEND_IMAGE="${BACKEND_IMAGE:-ghcr.io/oussamaelkamell/messagi-backend}"
STATE_FILE=.deploy-tag
PREVIOUS="$(cat "$STATE_FILE" 2>/dev/null || true)"

start() {
  export BACKEND_TAG="$1"
  echo "→ Starting $BACKEND_IMAGE:$BACKEND_TAG"
  docker compose pull --quiet backend
  docker compose up -d --no-build --remove-orphans
}

# The image's HEALTHCHECK calls /actuator/health; startup (incl. migrations) can take a while.
wait_healthy() {
  local id status
  id="$(docker compose ps -q backend)"
  for _ in $(seq 1 60); do
    status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$id" 2>/dev/null || echo missing)"
    case "$status" in
      healthy) return 0 ;;
      unhealthy) return 1 ;;
    esac
    sleep 3
  done
  return 1
}

start "$TAG"
if wait_healthy; then
  echo "$TAG" > "$STATE_FILE"
  # Pick up Caddyfile changes without dropping connections.
  docker compose exec -T caddy caddy reload --config /etc/caddy/Caddyfile >/dev/null 2>&1 || true
  # Old images (unused for a week) go; the running and recent ones stay for rollbacks.
  docker image prune -af --filter "until=168h" >/dev/null 2>&1 || true
  echo "✓ Deployed $TAG"
  exit 0
fi

echo "✗ $TAG is not healthy. Last backend logs:"
docker compose logs --tail=80 backend || true
if [ -n "$PREVIOUS" ] && [ "$PREVIOUS" != "$TAG" ]; then
  echo "↩ Rolling back to $PREVIOUS"
  start "$PREVIOUS"
  if wait_healthy; then echo "✓ Rolled back to $PREVIOUS"; else echo "✗ Rollback is not healthy either"; fi
fi
exit 1
