#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
./scripts/setup.sh
export OBS_DIR="${OBS_DIR:-$PWD/.local/observability}"
mkdir -p "$OBS_DIR"/{wallet-service,financial-gateway-simulator}/local .local
if [[ ! -s .local/grafana-password ]]; then
  (umask 077; openssl rand -hex 24 > .local/grafana-password)
fi
export GRAFANA_PASSWORD="${GRAFANA_PASSWORD:-$(cat .local/grafana-password)}"
export COMPOSE_FILE=compose.yaml:compose.monitoring.yaml
for option in "$@"; do
  case "$option" in
    --alerts) export COMPOSE_FILE="$COMPOSE_FILE:compose.alerts.yaml" ;;
    --datadog) export COMPOSE_FILE="$COMPOSE_FILE:compose.datadog.yaml" ;;
    *) echo "Usage: scripts/monitor.sh [--alerts] [--datadog]" >&2; exit 2 ;;
  esac
done
docker compose config --quiet
./mvnw -B -ntp verify
docker compose up -d --build
for port in "${WALLET_PORT:-8090}" "${BANK_PORT:-8091}" ; do
  curl --silent --fail --max-time 5 --retry 45 --retry-all-errors --retry-delay 2 "http://127.0.0.1:$port/actuator/health"
done
echo
echo "Grafana http://127.0.0.1:${GRAFANA_PORT:-13000} (admin, password in .local/grafana-password unless overridden)"
