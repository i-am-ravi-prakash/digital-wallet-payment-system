# Local wallet load test

## Measurements on an 8 GB Mac

Open [the interactive results](load-results.html) locally for the latency curves, sampled receipt queue and details of each run. Source revision `16ec5f3` ran with Docker Desktop sharing eight CPUs and 3.825 GiB. The standard simulator stayed running. The local generator shared the same Mac. Results are specific to this host, dataset, workload and test duration.

The stock burst completed 88 of 120 attempts. HTTP 429 stopped 28 reviews and four confirmations. Review alone can consume the last permitted POST of a minute. In this setup, the theoretical long-run ceiling from one IP is **1.5 sends/s** before any other POSTs. Use the following measurements to understand backend capacity under a larger IP budget.

| Concurrent senders | Successful sends/s | p50 ms | p95 ms | p99 ms |
|---:|---:|---:|---:|---:|
| 1 | 11.22 | 87 | 107 | 135 |
| 4 | 38.69 | 96 | 140 | 349 |
| 8 | 51.63 | 136 | 244 | 473 |
| 16 | 53.98 | 279 | 466 | 558 |
| 32 | 59.66 | 501 | 915 | 1,095 |
| 64 | 51.31 | 1,138 | 2,160 | 2,677 |
| 128 | 57.18 | 1,950 | 3,746 | 5,179 |

Throughput flattened while waiting times rose. At the end of the ramp, 2,118 receipts were outstanding and took 35.8 seconds to drain. Eight clients completed 6,636 payments in 120.1 seconds at **55.25 TPS**, with a 220 ms p95. The receipt backlog grew by roughly ten per second. A paced **42 TPS** run completed all 3,780 payments in 90.07 seconds at 190 ms p95. The queue fluctuated around a few dozen outstanding receipts.

At **50 scheduled sends/s**, all 4,500 succeeded over 90.074 seconds (49.96 TPS, p95 224 ms, p99 430 ms). Receipt p95 was 1.61 seconds versus 0.84 seconds at 42 TPS and 20.03 seconds during the eight-client hold. The final 28 receipts cleared within 0.42 seconds at 50 TPS. This is the highest tested rate without sustained queue growth. A longer soak with repeated trials is needed to set a production target.

The four read bursts completed 103,359 queries without errors. Peak throughput was 3,638.79 reads/s at 256 clients, with 190 ms p95 versus 25 ms at 32 clients. All 24 deposits and 24 withdrawals settled at 2.06 combined TPS, p95 7.78 seconds. BankWorker claims one job per 450 ms plus processing time. Test larger batches with bounded parallelism and idempotent reconciliation before increasing bank traffic.

The initial test client incorrectly wrapped the PIN proof for request acceptance. These preliminary runs left 246 synthetic requests pending after HTTP 400 and are excluded from the reported rates. The corrected client completed 416 request-and-accept workflows at 26.95/s (662 ms p95), then 4,488 mixed operations at 147.32/s (793 ms p95) with zero errors. The mixed workload included 897 sends and 449 accepted requests. It finished with about 980 receipts outstanding, so the pure-send ceiling should not be applied to mixed traffic.

The final audit included all runs and setup. It found 20,742 P2P transfers including 865 accepted requests, 48 settled bank operations and 144 seed credits. All 20,934 finalized records had receipts after drain, 41,868 ledger legs netted to zero, no funds remained reserved, and the wallet database reported no deadlocks. The 144 wallets retained ₹144,000 in aggregate. Both databases agreed on bank operations and balances.

The wallet container sampled about 6–7 CPU cores under pressure. PIN verification uses bcrypt inside a transaction with an eight-connection pool. The receipt publisher processes up to 50 rows sequentially, waiting on each Kafka send and SQL update, then sleeps 750 ms. Profile pool wait times and bcrypt CPU before tuning. Test batched publishing and bounded concurrency with replay tests. Keep PIN strength and idempotent receipt handling intact.

## Reproduce

Use Node 22+, Python 3, Docker Compose 2.24.4+ and JDK 21 on the Docker host. Run from the repository root. Reserve the Compose project name `walletbench` and port 18090 for these tests. Keep the generated session file private. Finish within the one-hour session lifetime.

```bash
./mvnw -B -ntp package
bash scripts/bench.sh start
node scripts/bench.mjs stock
bash scripts/bench.sh capacity
node scripts/bench.mjs ramp
node scripts/bench.mjs audit
node scripts/bench.mjs hold 8
node scripts/bench.mjs audit
node scripts/bench.mjs paced 42 90
node scripts/bench.mjs other
node scripts/bench.mjs audit
node scripts/bench.mjs paced 50 90
bash scripts/bench.sh check
node scripts/bench.mjs audit
```

The stock run registers 144 synthetic customers, funds each with ₹1,000 via a journaled simulator credit, waits for a fresh minute, then attempts 120 ₹1 payments with 16 concurrent clients. The server allows 180 POSTs per IP per fixed minute. Review and submit use two POSTs. A separate recipient lookup would use a third. Registration supplies the bearer tokens, so login and customer think time are excluded.

The capacity command rebuilds **only** the isolated wallet image from a scratch copy with the IP threshold raised to 180,000. It retains per-wallet throttles, challenge validation, bcrypt, JWT, idempotency, SQL, Kafka and bank processing. This variant is exclusively for local measurement. It shares the host's CPU and memory with any other running applications.

The ramp uses closed-loop clients. Each client starts another operation as soon as the last finishes. The hold repeats a selected concurrency for two minutes. For a fixed arrival rate, run e.g. `node scripts/bench.mjs paced 35 90` for 35 scheduled sends per second over 90 seconds. Up to 32 operations can be active and latency includes time waiting for a client. Allow receipts to drain between experiments.

The other workloads cover request creation and acceptance in one operation, a 48-operation bank burst with status polling every 300 ms, 75% balance and 25% history reads across four periods, then a repeating mix of five balances, two histories, two sends and one request with acceptance. Each user operation can involve multiple HTTP requests.

Each JSON line reports elapsed seconds including drain of in-flight clients, successful operations per second, error counts, successful latency percentiles in milliseconds and ten-second completion counts. Payment success means SUCCESS in the wallet. Receipt delivery is asynchronous. Monitor backlog and resources separately during traffic.

```bash
docker stats walletbench-wallet-1 walletbench-postgres-1 walletbench-kafka-1 walletbench-gateway-1
docker exec walletbench-postgres-1 psql -U wallet -d wallet -c "select count(*) as finalized, count(*) filter(where not sent) as unsent, (select count(*) from inbox) as received from outbox"
```

After the audit, remove the isolated stack and its test volume with `bash scripts/bench.sh clean`. The ordinary simulator project uses a different volume.
