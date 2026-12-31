#!/usr/bin/env bash
# Checks that this server can run Messagi before anything is started or stopped.
# Run by CI before deploy.sh; changes nothing.
set -uo pipefail
cd "$(dirname "$0")/.."

fail() { echo "✗ $1"; exit 1; }

command -v docker >/dev/null || fail "Docker is not installed on this server: https://docs.docker.com/engine/install/ubuntu/"
docker info >/dev/null 2>&1 || fail "$(id -un) can't use Docker. On the server: sudo usermod -aG docker $(id -un)"
docker compose version >/dev/null 2>&1 || fail "The Docker Compose plugin is missing. On the server: sudo apt install docker-compose-plugin"
[ -s .env ] || fail "No configuration: add the BACKEND_ENV secret in GitHub (see .env.example)."

for name in API_DOMAIN VPS_PUBLIC_IP WEB_APP_URL POSTGRES_PASSWORD JWT_SECRET TURN_SECRET MAIL_FROM; do
  grep -Eq "^$name=.+" .env || fail "$name is empty or missing in BACKEND_ENV."
done
. deploy/mode.sh
docker compose config --quiet || fail "The configuration is not valid (see the message above)."

# Ports 80 and 443 must be free, unless Messagi's own Caddy is the one using them or another
# project's Caddy forwards to it.
if [ -n "$SHARED" ]; then
  echo "Another Caddy handles HTTPS here: Messagi joins $EDGE_NETWORK as messagi-api."
elif [ -z "$(docker compose ps -q --status running caddy 2>/dev/null)" ]; then
  for port in 80 443; do
    if [ -n "$(ss -Htln "sport = :$port" 2>/dev/null)" ]; then
      echo "Containers running on this server:"
      docker ps --format '  {{.Names}} | {{.Image}} | {{.Ports}}'
      echo "Caddy installed as a system service: $(systemctl is-active caddy 2>/dev/null || true)"
      fail "Port $port is already used by another program. Nothing was changed."
    fi
  done
fi
echo "✓ Server is ready"
