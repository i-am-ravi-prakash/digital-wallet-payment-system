#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
./scripts/setup.sh
./mvnw -B -ntp verify
docker compose up -d --build
for port in 8090 8091; do
  for i in {1..100}; do
    if curl --max-time 2 -sf "http://127.0.0.1:$port/actuator/health" >/dev/null; then break; fi
    sleep 2
  done
  curl --max-time 5 -fsS "http://127.0.0.1:$port/actuator/health"
done
echo " Wallet ready at http://127.0.0.1:8090"
