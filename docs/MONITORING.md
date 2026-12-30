# Observe a payment and investigate a timeout

The wallet runs on its own. The optional monitoring stack adds Prometheus and Grafana. The optional Datadog Agent exports only configured application log files for log collection. The monitoring and investigation services do not need wallet database passwords.

```mermaid
flowchart LR
    W[Wallet] -->|Request ID| B[Bank simulator]
    W -->|Payment ID and request ID| K[Kafka receipts]
    W & B -->|JSON lines| L[Rotating log files]
    L -. optional Agent .-> D[Datadog]
    P[Prometheus] -->|Private scrape| W & B
    F[Grafana] -->|Queries| P
    F -->|Firing alert| G[Context Gateway]
    G -->|Scoped alert via Kafka| C[Incident Copilot]
    C -->|Read-only MCP| G
    G -->|Evidence| P & L
    G -. optional log search .-> D
    G --> S[Pinned Java snapshot]
```

## Find the running checkout from IntelliJ

A downloaded archive lacks the private .env file and .local directory. Compose reads variables even for logs and exec. If the default wallet is already running, open its original directory in IntelliJ. To locate it from any terminal on the Docker host, run

```bash
docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' digital-wallet-payment-system-wallet-1
```

Change into that directory before running Compose commands or accessing simulator credentials. Keep .env, the PIN CSV, logs and backups private. Running setup in a second checkout generates unrelated secrets. For quick checks independent of the current directory, use

```bash
docker logs --tail 20 -f digital-wallet-payment-system-wallet-1
# Ctrl+C stops following logs. Run the next command separately.
docker exec -it digital-wallet-payment-system-postgres-1 psql -U wallet -d wallet
# Type \q to exit psql.
```

## Follow a payment

Reload the phone simulator after an upgrade. Copy the eight-character reference in transaction history. Replace the example below with your reference or a full correlation ID.

```bash
python3 scripts/trace-payment.py 1c20546b
```

The script searches the active JSON files and prints times in IST. The simulator uses one correlation ID across lookup, confirmation, PIN retries, submission, bank work and receipt delivery. Request IDs distinguish individual HTTP attempts. Idempotency keys remain separate. Earlier payments only show events recorded by the version running at the time.

A rejected HTTP request has a numeric status and an allowlisted reason such as INVALID_TRANSACTION_PIN or INSUFFICIENT_FUNDS. No PIN, raw rejection message or payment amount is logged. TRANSACTION_PIN_VERIFIED alone does not mean that a payment committed. Approval consumption, balance locks, reservation changes, debits, credits and outcomes are logged after commit. Their timestamps indicate when the transaction committed and do not measure lock wait time.

The first panel on Payment health groups `wallet_payments_total` by type and outcome. The original aggregate panel remains available for historical comparisons. An accepted money request settles as P2P. A rejected authorization has no final payment outcome. Replaying a committed command does not increment the payment counter. Bank submissions count when settled. No historical events are backfilled.

## Local monitoring

Use Java 21 and Docker Desktop. Keep the normal Compose project name and the original .env to reuse the existing database. For an older password-based installation follow the [PIN migration guide](PINS.md) first.

```bash
./scripts/monitor.sh
python3 scripts/check-monitoring.py
```

The simulator stays on http://127.0.0.1:8090. Sign in at http://127.0.0.1:13000 as admin using the generated password in .local/grafana-password. The password initializes a new Grafana volume once. Prometheus is available locally on port 19090. Both services retain their public health checks. Only containers can scrape port 9095. No Datadog key is needed.

| Dashboard | Useful question |
| --- | --- |
| Payment health | Are completed payments falling as HTTP p95 increases? |
| JVM and application | Is either service unreachable or under CPU or heap pressure? |
| Database connection pools | Are threads waiting for Hikari connections? |
| Reconciliation and Kafka | Are bank operations pending or receipt events accumulating? |

A payment event counts a committed state transition. A submission and a final result can belong to the same payment. HTTP requests include polling. Retries do not imply failed settlement. A blank panel can mean no observations yet. Prometheus scrapes every 10 seconds and retains up to 24 hours or 300 MB of time series. Grafana and Prometheus have 256 MiB and 224 MiB container limits. On an 8 GB Mac run one wallet stack at a time, use the native small model or demo mode, and leave the optional Agent off unless needed.

## Correlation and privacy

Send an optional UUID in X-Correlation-ID. The response contains the accepted or generated value. Use a random ID for each payment journey. Each HTTP attempt also gets a server-generated X-Request-ID. Bank work, callbacks and the Kafka receipt path reuse the payment's correlation ID across retries. Existing records with no context fall back to the payment UUID. The new nullable columns in wallet V6 and bank V3 require no backfill.

Log files live under .local/observability/<service>/local/application.log. The formatter keeps event names, time, service, environment, level, validated UUIDs and selected exception types and source locations. It discards arbitrary application messages, payloads, exception messages and unrelated MDC fields. Framework events have limited detail as a result. Identifiers stay out of metric labels. The log file rolls at 4 MB with a 16 MB archive budget per service. Treat local logs and snapshots as private.

## Optional alerts and investigation

Set COPILOT_DIR and GATEWAY_DIR to the absolute paths of the other two checkouts. Keep the three projects in separate Compose projects. The following assumes the default wallet network name and a local Mac.

```bash
export GATEWAY_DIR
(cd "$COPILOT_DIR" && ./scripts/setup.sh)
export WEBHOOK_TOKEN="$(sed -n 's/^WEBHOOK_TOKEN=//p' "$COPILOT_DIR/.env")"
export GATEWAY_EVIDENCE_DIR="$PWD/.local/observability"
export SERVICE_REGISTRY="$(./scripts/context-snapshot.sh)"
export TELEMETRY_NETWORK=digital-wallet-payment-system_telemetry
export PROMETHEUS_URL=http://prometheus:9090
./scripts/monitor.sh --alerts
(cd "$COPILOT_DIR" && COMPOSE_FILE=compose.yaml:compose.mac.yaml:compose.telemetry.yaml ./scripts/dev-up.sh --mode demo)
CHECK_ALERTS=1 python3 scripts/check-monitoring.py
```

For live analysis run `(cd "$COPILOT_DIR" && ./scripts/mac-live.sh)` with the same exported settings. Use only trusted local checkouts. The registry pins committed source and marks deployment unconfirmed. Rebuild the wallet and refresh the snapshot and gateway registry after source changes. A snapshot has no Git history. Only the gateway joins the extra network. It can read the evidence directory and scoped Prometheus summaries. No model receives a database login or an arbitrary PromQL interface.

The five rules cover a bank retry, a persistent outbox backlog, wallet server errors, a scrape failure and a callback retry. They are deliberately sensitive for a simulator. Grafana sends only firing notifications to the gateway. In Copilot inspect the alert time, logs, source line, metric samples and actual citations. An escalation is a request for human review. The investigator cannot move funds.

## Optional Datadog export

Only when authorized, export DD_API_KEY and the correct DD_SITE in the launching shell. Run `./scripts/monitor.sh --datadog` and add `--alerts` if needed. The Agent has no Docker socket mount. It tails the two configured files and can send its own host telemetry. For hosted evidence search, configure the gateway separately with DD_URL, DD_API_KEY, DD_APP_KEY and `"logs":"datadog"` in the relevant registry entries. Verify the service and env:local tags in Datadog. Avoid exporting credentials in a shared shell.

## Stop and test safely

To stop monitoring without deleting data, run `GRAFANA_PASSWORD=unused docker compose -f compose.yaml -f compose.monitoring.yaml stop grafana prometheus`. Stop the optional Agent explicitly with the same Compose files and credentials used to start it. Provisioned alerts persist in Grafana's database. Pause alert rules before disconnecting the gateway. Return to the basic wallet with `./scripts/start.sh`. Never use volume deletion as an upgrade step.

The following tests create synthetic customers and simulated payments. The journey check uses Node 22 or newer to run the actual form handlers with a simulated DOM, scripted PIN input and real local HTTP calls. Use a separate Compose project and distinct ports. Stop any earlier test project before reusing its ports.

```bash
export COMPOSE_PROJECT_NAME=walletobs WALLET_PORT=18090 BANK_PORT=18091
export PROMETHEUS_PORT=29090 GRAFANA_PORT=23000 OBS_DIR="$PWD/.local/obs-test"
./scripts/monitor.sh
python3 scripts/check-monitoring.py
python3 scripts/check-telemetry.py
node scripts/check-journey.mjs
./scripts/check-migration.sh
./scripts/check-ledger.sh
```

The timeout probe checks a single deposit through bank acceptance, a lost response, reconciliation, settlement, publication and receipt. It checks the same correlation ID in both service logs. For an alert test connect this isolated project with its own evidence directory and walletobs_telemetry network, enable alerts, and allow at least two scrapes before the probe.

[Local validation and performance observations](MONITORING-VALIDATION.md)
