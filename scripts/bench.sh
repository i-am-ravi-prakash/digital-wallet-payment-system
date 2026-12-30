#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
d=.local/bench
mkdir -p "$d"
export COMPOSE_PROJECT_NAME=walletbench COMPOSE_FILE=compose.yaml:scripts/bench.compose.yaml
export COMPOSE_ENV_FILES="$d/secrets"
if [[ ${1:-} != start && ! -f $d/secrets ]]; then
  echo 'No benchmark run found'
  exit 1
fi
case "${1:-}" in
  start)
    umask 077
    [[ ! -e $d/secrets ]] || { echo 'Existing run. Check it before cleanup.'; exit 1; }
    for key in POSTGRES_PASSWORD BANK_DB_PASSWORD WALLET_DB_PASSWORD SERVICE_TOKEN JWT_SECRET PIN_PEPPER; do
      echo "$key=$(openssl rand -hex 32)" >> "$d/secrets"
    done
    docker compose up -d --build ;;
  capacity)
    mkdir -p "$d/build/wallet-service"
    mkdir -p "$d/build/telemetry"
    cp -R telemetry/src telemetry/pom.xml "$d/build/telemetry/"
    cp pom.xml Dockerfile "$d/build/"
    cp -R wallet-service/src wallet-service/pom.xml "$d/build/wallet-service/"
    mkdir -p "$d/build/financial-gateway-simulator"
    cp financial-gateway-simulator/pom.xml "$d/build/financial-gateway-simulator/"
    python3 - <<'PY'
from pathlib import Path
p=Path('.local/bench/build/wallet-service/src/main/java/com/ravi/wallet/WalletApplication.java')
s=p.read_text()
target='pins.throttle("ip:"+request.getRemoteAddr(),180)'
assert s.count(target)==1
p.write_text(s.replace(target,target.replace('180','180000')))
PY
    ./mvnw -o -B -ntp -f "$d/build/pom.xml" -pl wallet-service -am -DskipTests package
    docker build --build-arg MODULE=wallet-service -t walletbench-wallet "$d/build"
    docker compose up -d --no-deps --no-build --force-recreate wallet ;;
  check) bash scripts/check-ledger.sh; exit ;;
  clean)
    docker compose down -v
    python3 - <<'PY'
from pathlib import Path
for name in ['secrets','users.json']:
    Path('.local/bench',name).unlink(missing_ok=True)
PY
    exit ;;
  *) echo 'Usage: bench.sh start|capacity|check|clean'; exit 1 ;;
esac
for i in {1..90}; do
  if curl -sf --max-time 2 http://127.0.0.1:18090/actuator/health; then exit 0; fi
  sleep 1
done
exit 1
