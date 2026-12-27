# Digital Wallet & Payment Processing System

A local INR wallet simulator with a browser console, two Spring Boot services and a Kafka receipt stream. Send a payment by mobile number, approve a request from their side, or watch what happens when the bank accepts a withdrawal and its response arrives too late.

All balances are synthetic. The application has no external bank or payment provider connections. Use made-up handles and passwords.

## Run on your Mac

Start Docker Desktop. Install JDK 21, Python 3, curl and OpenSSL. Open this folder in IntelliJ as a Maven project and run from its terminal.

```bash
./scripts/start.sh
```

Open [Rupee at localhost:8090](http://127.0.0.1:8090). Select **Try two demo wallets**. The app registers two synthetic users and initiates a ₹500 deposit for Ravi. Each simulated bank account starts with ₹10,000. Allow a few seconds for bank settlement.

Each new or existing wallet has a unique simulated 10-digit Indian mobile number. Find **My mobile** on the balance card and use **Copy** to share the digits. For **Send** or **Request**, enter the other wallet's number without +91 or spaces. Check the handle and number in the confirmation prompt. These numbers are local aliases only. Never call or text them. Sign in with your existing handle and password.

1. Send ₹125.50 to Amit using his prefilled number. Ravi should have ₹374.50 available.
2. Select **Request**, enter ₹25 and submit. Use the header selector to switch to Amit, then choose **Incoming** and **Pay now**. Ravi should now have ₹399.50.
3. Switch back to Ravi. Under **Withdraw**, choose **15 second delay** and withdraw ₹100. Available funds fall to ₹299.50 while ₹100 is on hold. After confirmation the hold clears and the simulated bank balance increases.
4. Use **Add** to test a declined deposit or duplicate callback. Choose a date and a calendar period in history to inspect earlier attempts.

Demo login tokens live in this tab and expire after one hour. Demo data remains in PostgreSQL. To return in another session, create your own wallet with a handle and password instead of using temporary accounts. Sign out to change accounts.

```bash
docker compose ps
docker compose logs --tail 80 wallet gateway
docker compose stop
```

Use the same start script after a stop. Keep the generated `.env` with its original database volume. Changing credentials without updating existing database roles prevents startup. The two published ports, 8090 and 8091, bind to loopback. PostgreSQL and Kafka are internal. No AI or incident copilot service is required.

## Design

```mermaid
flowchart LR
  UI[Browser] --> W[Wallet API 8090]
  W --> DB[(Wallet database)]
  W -->|Collect or pay out| G[Gateway simulator 8091]
  G --> B[(Bank database)]
  G -->|Wake up reconciler| W
  W -->|Query operation status| G
  DB --> O[Outbox publisher]
  O --> K[Kafka]
  K --> I[Receipt consumer]
  I --> DB
```

| Component | Responsibilities |
| --- | --- |
| [Wallet](wallet-service/src/main/java/com/ravi/wallet/) | JWT login, peer transfers, request decisions, balance reservations, history, bank reconciliation, Kafka receipts |
| [Financial simulator](financial-gateway-simulator/src/main/java/com/ravi/gateway/) | Payment collection, bank payouts, synthetic balances, delayed outcomes and callback delivery |
| [Database bootstrap](infra/init.sql) | Separate roles and databases within a single PostgreSQL server |

The Java services each use a 256 MiB heap cap and Kafka uses a 384 MiB heap cap. Actual container memory also includes non-heap allocations. Starting the project leaves other Docker projects alone.

## Verify

```bash
./mvnw verify
# The following commands need the running stack
python3 scripts/acceptance.py
./scripts/check-ledger.sh
./scripts/check-dlt.sh
```

The Maven tests cover calendar boundaries. The acceptance suite creates three fresh users, tries eight concurrent spends and eight simultaneous approvals, checks unauthorized access, exercises bank fault modes and verifies history pagination. The ledger check reads a consistent database snapshot. The optional dead-letter check submits an invalid receipt ID and looks for it on the DLT. It deliberately causes a consumer error.

[API guide](docs/API.md) · [Generated OpenAPI JSON](http://127.0.0.1:8090/v3/api-docs) · [Consistency and failure handling](docs/DESIGN.md)

## Scope

The project supports INR only and one simulated bank account per user. Fault selection is deliberately available to wallet users for local testing. This is a learning environment with local HTTP, a shared internal service token and short-lived browser bearer tokens. It does not handle real customer data, real payment rails, KYC, card details, chargebacks or refunds. There is no public deployment or incident copilot integration.
