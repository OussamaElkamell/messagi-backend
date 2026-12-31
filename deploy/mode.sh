# Sourced by preflight.sh and deploy.sh, from the repository root. If the front Caddy's network
# exists on this server, run behind it; otherwise Messagi's own Caddy owns ports 80 and 443.
export EDGE_NETWORK="${EDGE_NETWORK:-seov-prod_internal}"
if docker network inspect "$EDGE_NETWORK" >/dev/null 2>&1; then
  export COMPOSE_FILE=docker-compose.yml:docker-compose.shared.yml
  SHARED=yes
else
  export COMPOSE_FILE=docker-compose.yml
  SHARED=
fi
