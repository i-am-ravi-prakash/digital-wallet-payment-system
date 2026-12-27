#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Test only the local single-partition simulator.
marker="invalid-$(openssl rand -hex 10)"
topic=wallet.payment.finalized.v1
kafka_cli() {
  local command="$1"
  shift
  docker compose exec -T kafka "/opt/kafka/bin/$command.sh" --bootstrap-server kafka:9092 "$@"
}
kafka_cli kafka-topics --create --if-not-exists --topic "$topic-dlt" --partitions 1 --replication-factor 1
offset=$(kafka_cli kafka-get-offsets --topic "$topic-dlt" --time -1 | awk -F: '$2==0 {print $3}')
[[ "$offset" =~ ^[0-9]+$ ]]
printf '%s\n' "$marker" | kafka_cli kafka-console-producer --topic "$topic"
kafka_cli kafka-console-consumer --topic "$topic-dlt" --partition 0 --offset "$offset" \
    --max-messages 1 --timeout-ms 25000 | grep -Fx "$marker"
