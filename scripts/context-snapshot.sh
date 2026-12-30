#!/usr/bin/env bash
# Prepare an operator-owned source snapshot. Only committed Java sources are included.
set -euo pipefail
cd "$(dirname "$0")/.."
dir="${OBS_DIR:-$PWD/.local/observability}"
revision=$(git rev-parse HEAD)
if [[ -n $(git status --porcelain -- wallet-service/src/main/java financial-gateway-simulator/src/main/java telemetry/src/main/java) ]]; then
  echo "Commit the instrumented source before creating a pinned snapshot." >&2
  exit 1
fi
mkdir -p "$dir"
for service in wallet-service financial-gateway-simulator; do
  folder="$dir/$service/local/source/$revision"
  mkdir -p "$folder"
  git archive "$revision" "$service/src/main/java" | tar -xf - -C "$folder"
done
python3 - "$revision" <<'PY'
import json,sys
print(json.dumps([dict(service=name,environment='local',logs='file',repository='i-am-ravi-prakash/digital-wallet-payment-system',
    root=name,revision=sys.argv[1],deployed=False,snapshot=True,metrics=True)
    for name in ['wallet-service','financial-gateway-simulator']]))
PY
