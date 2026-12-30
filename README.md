# Digital Wallet & Payment Processing System

**Rupee** is a digital wallet simulator that lets two customers send money, request a payment and move funds between a wallet and a simulated bank. Two browser-based phones show both sides of a transaction. All balances are fictional and denominated in Indian rupees.

The central engineering question is **when can the wallet safely show money as available?** A peer transfer can update both wallets in one database transaction. A bank withdrawal can remain uncertain even after the bank has paid out.

## Customer features

| In the wallet | What the customer can do |
| --- | --- |
| Peer payments | Send money by mobile number after confirming the recipient’s name, or request money from another customer. |
| Bank transfers | Add money from a linked bank account or withdraw wallet funds to it. |
| Account activity | Check available funds and review weekly, monthly, quarterly or yearly transaction history. |

## System architecture

**Java 21 · Spring Boot · PostgreSQL · Apache Kafka · Docker**

Two Spring Boot services own separate databases. The wallet records payments and balances. The bank simulator processes deposits and payouts independently, including delayed and declined transactions.

```mermaid
flowchart TD
    UI["Two phone simulators"] --> W["Wallet service"]
    W -->|Payments and balances| DB[("Wallet database")]
    W -->|Submit or check a transfer| G["Bank simulator"]
    G --> B[("Bank database")]
    G -.->|Notify wallet to check status| W
    DB -->|Pending receipt events| P["Outbox publisher"]
    P --> K["Kafka"]
    K --> C["Receipt consumer"]
    C -->|Record receipt| DB
```

The publisher and consumer run inside the wallet service. Kafka carries payment IDs for receipts. PostgreSQL records the movement of money, so a delay in receipt delivery does not delay a peer transfer.

## Peer transfers and money requests

A customer signs in with an MPIN and uses a separate transaction PIN to approve payments. A request moves no money when it is created. Once the payer accepts, it follows the same path as a direct transfer.

```mermaid
flowchart TD
    S["Send by mobile number"] --> P["Payer reviews and approves with PIN"]
    R["Request money"] --> Q{"Request outcome"}
    Q -->|Payer chooses to pay| P
    Q -->|Rejected, cancelled or expired| N["No money moves"]
    P --> L["Lock both balances in wallet ID order"]
    L --> F{"Enough available funds?"}
    F -->|No| X["Roll back the transfer"]
    F -->|Yes| T["Commit debit, credit, ledger entry and receipt event together"]
```

If the payer has insufficient funds, the wallet also rolls back the acceptance. The request stays pending until it is paid, rejected, cancelled or expires after seven days.

## Bank deposits and withdrawals

The wallet assigns one payment ID to each bank transfer. A background worker checks the bank for that ID before submitting an instruction. If a response gets lost, the worker can check again without creating a second transfer.

```mermaid
flowchart TD
    D["Bank to wallet"] --> P["Record pending deposit"]
    W["Wallet to bank"] --> H["Check funds and reserve withdrawal amount"]
    P --> C["Check bank status by payment ID"]
    H --> C
    C -->|No record| S["Submit using the same ID"]
    C -->|Existing record| O{"Bank outcome"}
    S --> O
    C -->|No response| U["Keep pending and retain any hold"]
    O -->|Unknown| U
    U -->|Retry later| C
    O -->|Success| A["Credit deposit or debit withdrawal and clear hold"]
    O -->|Failure| B["Leave balance unchanged and release any hold"]
```

### What if a ₹300 withdrawal times out?

A customer starts with ₹1,000. While the outcome is unknown, the wallet prevents the customer from spending the same ₹300 again. A timeout alone never releases the hold.

| Bank status | Wallet balance | On hold | Available to spend |
| --- | ---: | ---: | ---: |
| Awaiting confirmation | ₹1,000 | ₹300 | ₹700 |
| Confirmed success | ₹700 | ₹0 | ₹700 |
| Confirmed failure | ₹1,000 | ₹0 | ₹1,000 |

## Engineering challenges and design decisions

| Challenge | Design decision |
| --- | --- |
| A customer retries a payment | An idempotency key identifies the original instruction. Matching retries return the same ID. Different details under the same key are rejected. |
| Two payments compete for the same funds | PostgreSQL locks the balance rows and checks available funds before debiting. Locking in wallet ID order reduces deadlock risk. |
| A transfer fails halfway through | Both balances and the double-entry ledger posting commit in a single transaction. Amounts use integer paise. |
| Bank notifications arrive late or twice | A notification triggers a status lookup. Only a pending payment can settle, so a second response cannot post another debit or credit. |
| Kafka is unavailable after a payment | A transactional outbox saves the receipt event with the payment result. The publisher retries until Kafka acknowledges it. |
| A receipt event is repeated or invalid | The consumer deduplicates by payment ID and routes unrecoverable events to a dead-letter topic. |

## Performance benchmarks

**49.96 successful peer transfers per second** was the highest tested rate without sustained receipt backlog growth. All 4,500 transfers completed in 90 seconds. Payment latency was 224 ms at the 95th percentile, while receipt delivery took 1.61 seconds at the same percentile.

| Workload | Successful operations per second | 95th-percentile latency |
| --- | ---: | ---: |
| Peer transfers, 32 concurrent senders, peak observed | 59.66 | 915 ms |
| Peer transfers, paced at 50 per second | 49.96 | 224 ms |
| Create and accept a money request | 26.95 | 662 ms |
| Bank deposits and withdrawals, including settlement | 2.06 | 7.78 s |
| Balance and history reads, 256 concurrent clients | 3,638.79 | 190 ms |

The receipt publisher became a bottleneck. At 55.25 transfers per second over two minutes, the backlog grew by roughly ten receipts per second. After all runs drained, the audit found receipts for all **20,934 finalized records**, and the **41,868 ledger entries** summed to zero.

These local measurements used an 8 GB Mac with 144 synthetic customers and the load generator on the same host. The isolated benchmark raised the per-IP limit from 180 to 180,000 POSTs per minute. With the default limit, 88 of 120 attempts succeeded in a single-IP burst. The figures describe these workloads and test durations only.

[Monitoring and incident investigation](docs/MONITORING.md) · [Benchmark report](docs/LOAD-TEST.md) · [Payment design and failure handling](docs/DESIGN.md) · [Wallet API](docs/API.md) · [PIN and payment approvals](docs/PINS.md)
