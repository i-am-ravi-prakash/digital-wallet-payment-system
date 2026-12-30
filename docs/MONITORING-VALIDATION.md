# Local validation record

The host was an Apple Silicon Mac with 8 GiB RAM, Java 21 and a Docker Desktop VM limited to approximately 3.82 GiB. Measurements below are development observations on this machine.

| Check | Observed result |
| --- | --- |
| Backup and restore | Two PostgreSQL custom-format dumps restored into a separate Compose project |
| Migration comparison | Matching counts and row fingerprints before and after the upgrade across 11 tables, excluding only the two newly added null fields |
| Existing data | 1,019 users, wallets, balances, credential records and bank accounts each. 1,055 payments, 1,045 journal rows, 20 requests, 1,119 audit entries, 82 commands and 24 bank operations |
| Java checks | Seven wallet reactor tests passed |
| Legacy schema | Both migration paths passed inside rolled-back test schemas |
| Functional suite | Ten acceptance checks passed on the restored copy, including concurrent spending, duplicate callbacks, rejected requests, ambiguous outcomes and authorization expiry |
| Trace | A separate synthetic timeout retained the same UUID through both services, reconciliation, outbox publication and receipt. A single 100-paise credit settled |
| Monitoring | Two successful scrape targets, five validated recording rules and four dashboards. Five Grafana rules evaluated with healthy status |
| Triage | A firing Grafana alert reached the gateway and Copilot via Kafka. Scripted analysis collected the timeout, source location and service metrics. The source snapshot had no Git changes available |
| External integrations | Datadog configuration rendered with a placeholder. Hosted log ingestion and search remain unverified |

## Performance sample

After five warm-up reads, four Python worker threads made 100 authenticated balance requests with a fresh synthetic account. The original wallet, isolated copy, monitoring and scripted investigation stacks ran concurrently. All 100 requests succeeded in 1.87 seconds. Throughput was 53.38 reads/s, p50 was 52.4 ms and p95 was 198.5 ms. The ledger check returned zero net imbalance. This sample does not measure payment capacity or isolate instrumentation overhead.

One Docker snapshot showed Grafana at 75.1 MiB and Prometheus at 70.45 MiB. Those are point measurements. The host used over 6 GiB of swap during combined testing. Running duplicate wallet stacks on this machine creates substantial memory pressure. Stop redundant containers and use one native model at a time.

## Model follow-up

The Mac ran a real Qwen 2.5 1.5B follow-up through native Ollama on the Grafana incident after the test wallet stopped. The initial unconstrained response failed validation and escalated. With constrained reporting, a second investigation finished in 86 seconds using two model calls and four MCP reads. It cited the bank timeout log and corresponding source line. The report did not establish why the bank timed out. The test harness deliberately delayed the response after the bank committed. The model did not receive that test label.

The metrics were collected before the test wallet stopped. The alert, log and source evidence remained available during inference. The live run did not benchmark simultaneous model inference and payment traffic.

## Payment journey update

A subsequent upgrade added one panel to Payment health, bringing the dashboard suite to 17 queries. All passed on the isolated and original stacks. The database schema was unchanged. The newer baseline contained 1,019 users, wallets, balances, credentials and bank accounts each, 1,056 payments, 1,046 journal rows and 1,056 inbox and outbox rows each. Row checksums matched across 13 tables after the update. All 2,092 ledger legs summed to zero.

Seven Java tests and ten acceptance checks passed. The simulator handler test used a simulated DOM and real HTTP against the isolated stack. A rejected PIN and retry shared a correlation ID across five distinct HTTP requests with a single committed debit, credit and receipt. Six insufficient-funds rejections emitted no committed balance events. Prometheus and the newly created database rows agreed on five successful P2P transfers, two successful deposits, two successful withdrawals, one failed deposit and one failed withdrawal.
