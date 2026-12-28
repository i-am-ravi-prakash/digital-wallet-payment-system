# How a rupee moves

## Customer and wallet identity

```mermaid
erDiagram
    users ||--|| wallets : owns
    wallets ||--|| wallet_balance : tracks
    wallets ||--|| wallet_credentials : authenticates
    wallets ||--o{ payment_challenges : reviews
    wallets ||--o{ payments : initiates
    wallets ||--o{ journal : posts
```

Registration commits the user, INR wallet and zero balance atomically. A unique foreign key on wallets.user_id limits each customer to one wallet. The balance primary key is also a foreign key to wallets.wallet_id. The ledger check detects missing rows. PostgreSQL computes available_balance from total_balance minus reserved_balance and checks that holds cannot exceed funds. The users table stores mobile numbers. V4 adds wallet_credentials with separate salted hashes and independent attempt counters. See [PIN approval and upgrade](PINS.md).

V3 renames the existing wallet key in place. Every original wallet gets a new customer UUID. Tokens, bank accounts, payments, requests, command keys and journal entries continue referencing the original wallet UUID. Migration copies credentials and balances and checks them before removing the old columns. The existing sequence moves to users.mobile_number. Unknown historical profile fields stay null. The wallet_summary view joins the three records and converts paise to rupees.

Before upgrading a populated installation, stop writers and take private pg_dump backups of wallet and bank. Follow the [PIN upgrade instructions](PINS.md) before starting V4 with existing customers. Flyway runs each PostgreSQL migration transactionally. Run `./scripts/check-ledger.sh` afterwards. The previous binary needs the old schema. For rollback, stop writers and restore a matching backup to an isolated instance before switching back. The migration regression test runs V1 through V4 inside a temporary test schema and rolls back.

## Internal transfers

A transfer starts with the authenticated wallet ID. The client supplies the recipient’s simulated mobile number, which resolves to the existing wallet UUID. Registration assigns a random internal handle with a database uniqueness check. The customer API neither accepts nor returns it. The V2 migration assigns each wallet a unique 10-digit string with a PostgreSQL sequence, including rows created before the upgrade. Sequence gaps are normal. UUIDs remain the keys for authentication, bank accounts, requests and ledger postings. The UI previews the recipient before submission and the service resolves the address inside the transaction.

Numbers are predictable simulator aliases. Authenticated lookup exposes a matching name and allows enumeration. A public service would need verified ownership, reassignment controls, rate limits and privacy safeguards.

The service claims a unique (owner, idempotency key) with the operation fingerprint and resulting UUID in the same database transaction as the transfer. Concurrent duplicates wait for the writer. A rollback releases the key. A successful replay returns the same ID and may show a newer settlement state.

Before a new instruction, shared locks on the customer and wallet rows keep their active status stable. Frozen wallets allow viewing history but cannot initiate new payments. Settlement of an already submitted bank operation continues. For transfers, both wallet_balance rows are locked in UUID order using FOR NO KEY UPDATE. The debit condition checks total minus reserved at the database. The peer credit, success record, audit record, balanced journal posting and outbox record all commit together. A posting stores one strictly positive amount and its debit and credit accounts, with NULL denoting external bank clearing. The ledger_entries view expands each posting into equal and opposite signed legs.

A money request itself moves nothing. A pending request expires after seven days. Accept, reject and cancel serialize on the request row. Acceptance checks the payer, expiry and funds and uses the same transfer transaction. A failed debit rolls back acceptance. The scheduled expiry sweep runs every ten seconds, while the write predicate enforces the deadline immediately.

## Crossing the bank boundary

A deposit creates a pending payment. A withdrawal additionally increases reserved funds in that transaction. The worker claims due work with SKIP LOCKED and commits a retry time before network I/O. Status is looked up first. Only a missing operation triggers a POST. The same UUID and original parameters are reused throughout.

The simulator stores the operation, checks amount, owner, direction and fault on replay, and updates its bank balance in its own transaction. The authenticated callback contains only the operation ID and wakes the wallet worker. The wallet validates the response fields and conditionally changes a PENDING payment to a terminal state. Any concurrent or late response that loses this update cannot post another debit or credit.

| Bank outcome | Deposit | Withdrawal |
| --- | --- | --- |
| SUCCESS | Credit wallet | Subtract from total and release hold |
| FAILED | No credit | Release hold without a debit |
| Unknown | Leave pending | Keep the full hold |

The status worker keeps retrying unresolved outcomes with a delay capped at 30 seconds. A permanent outage can leave money on hold indefinitely. An operational deployment would need an investigation queue, alerts and an authorized manual reconciliation procedure.

## Delivery and failures

PostgreSQL owns settlement. Kafka carries only finalized payment UUIDs for receipts. A publisher marks an outbox row sent after the broker acknowledgement. A crash in between can repeat publication. The consumer inserts an inbox row keyed by payment UUID, so duplicate delivery cannot duplicate the receipt. The history API joins to this record. The consumer retries transient errors twice and forwards unrecoverable records to wallet.payment.finalized.v1-dlt.

For a local recovery experiment, stop only the simulator with `docker compose stop gateway`. Submit a withdrawal from a funded wallet, check the hold and then use `docker compose start gateway`. Confirm the transfer settles and the hold clears. The wallet can still serve balances while the bank is offline.

## Boundaries

One local broker and one database server keep resource usage low. Wallet and bank use separate databases and roles. PostgreSQL uses a named volume. Kafka container recreation may discard broker history. Committed wallet history and consumed receipts remain in PostgreSQL. The simulator prioritizes comprehensible failure paths over throughput. It does not promise high availability, disaster recovery or production banking controls.

The browser stores tokens in session storage. Sign-out clears local access, while issued tokens remain usable until expiry. No rate limiter, token revocation store or external secret manager is included. Keep both HTTP endpoints local. The ledger and audit triggers reject row updates and deletes, but a privileged database administrator can change schema and data.
