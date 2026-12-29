# Running the wallet locally

Use fictional names and test PINs. All balances and bank accounts are simulated.

## Sign-in and approvals

Enter a mobile number, then use the masked keypad for the MPIN. Approve sends, requests, request acceptance and both bank directions with the transaction PIN. Review the name and amount before approving. Reject and cancel require a session only. Use **Account** to change either PIN with its current value. Changes sign you out everywhere. Five consecutive failures lock the affected PIN for 15 minutes.

**Upgrading a populated V3 database?** Follow [the one-time upgrade](PINS.md) before starting the new service. Your old password and sessions will stop working. Keep the private PIN list and original `.env` with your local simulator. Never use real PINs.

## Run on your Mac

Start Docker Desktop. Install JDK 21, Python 3, curl and OpenSSL. Open this folder in IntelliJ as a Maven project and run from its terminal.

```bash
./scripts/start.sh
```

Open [Rupee at localhost:8090](http://127.0.0.1:8090). Sign in or select **Create a wallet**. For the walkthrough, create two fictional wallets (Ravi and Amit) in the [side-by-side simulator](http://localhost:8090/dual.html). Save each assigned mobile number. Each simulated bank account starts with ₹10,000. In Ravi’s wallet, use **Add** to deposit ₹500 and allow a few seconds for settlement.

Each new or existing wallet has a unique simulated 10-digit Indian mobile number. Tap the copy icon next to the mobile number on the balance card to share the digits. For **Send** or **Request**, enter the other wallet's number without +91 or spaces. Check the recipient name and mobile number in the confirmation prompt. These numbers are local aliases only. Never call or text them. Sign in with your assigned mobile number plus your six-digit MPIN.

1. Send ₹125.50 to Amit using his mobile number. Ravi should have ₹374.50 available.
2. Select **Request**, enter ₹25 and submit. Switch to Amit’s phone, then choose **Requests → Incoming** and **Pay now**. Ravi should now have ₹399.50.
3. Switch back to Ravi. Under **Withdraw**, choose **15 second delay** and withdraw ₹100. Available funds fall to ₹299.50 while ₹100 is on hold. After confirmation the hold clears and the simulated bank balance increases.
4. Use **Add** to test a declined deposit or duplicate callback. Choose a date and a calendar period in **Activity** to inspect earlier attempts.

Login tokens live in this tab and expire after one hour. Demo data remains in PostgreSQL. To return in another session, select **Create a wallet** and provide a fictional full name, optional test email and two different six-digit PINs. Save the mobile number displayed on the home screen for future sign-ins. Sign out to change accounts.

```bash
docker compose ps
docker compose logs --tail 80 wallet gateway
docker compose stop
```

Use the same start script after a stop. Keep the generated `.env` with its original database volume. Changing credentials without updating existing database roles prevents startup. The two published ports, 8090 and 8091, bind to loopback. PostgreSQL and Kafka are internal. No AI or incident copilot service is required.

## Customers and balances

Flyway V3 moves customer details to `users`, keeps the original wallet UUID in `wallets.wallet_id` and stores paise in `wallet_balance`. V4 replaces password hashes with separate wallet credentials. Existing mobile numbers and history stay intact. If a migrated profile has no name the app falls back to its mobile number. A simulated 15-digit account number appears on the signed-in wallet dashboard.

Use the database-only `wallet_summary` view to see each customer, wallet and INR balance. To browse all application tables offline, run the exporter with Python 3.9+ while PostgreSQL is running.

```bash
docker compose exec -T postgres psql -U wallet -d wallet -c 'TABLE wallet_summary'
python3 scripts/explore.py
open .local/wallet-data/explorer.html
```

Regenerate after changes. The HTML and JSON snapshots contain private simulator records with credential hashes redacted. Keep them local. See [migration and locking details](DESIGN.md).

## Optional local customer data

With both services running, run `python3 scripts/seed-customers.py` from the repository root. This fills missing names and emails on legacy profiles, registers 1,000 fictional customers through the local API, and provisions missing bank accounts by wallet UUID. New wallets start at ₹0 with ₹10,000 in the simulated bank. No payments are generated. Account numbers are simulator identifiers only.

The script stores the new test credentials in the ignored, private `.local/seed-pins.csv` before registration. Keep this file with your local database and never publish it. Use the generated `.local/mobile-pins.csv` for mobile sign-in. Repeating the command with the same file skips matching seed emails and completes any missing bank mappings. Run `python3 scripts/explore.py` to refresh the offline explorer.

## Verify

```bash
./mvnw verify
# The following commands need the running stack
./scripts/check-migration.sh
python3 scripts/acceptance.py
./scripts/check-ledger.sh
./scripts/check-dlt.sh
```

The Maven tests cover calendar boundaries. The acceptance suite creates three fresh users, tries eight concurrent spends and eight simultaneous approvals, checks unauthorized access, exercises bank fault modes and verifies history pagination. The ledger check reads a consistent database snapshot. The optional dead-letter check submits an invalid receipt ID and looks for it on the DLT. It deliberately causes a consumer error.

[API guide](API.md) · [Generated OpenAPI JSON](http://127.0.0.1:8090/v3/api-docs) · [Consistency and failure handling](DESIGN.md)
