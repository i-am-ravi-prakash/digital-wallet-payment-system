# Wallet API

Base URL is `http://127.0.0.1:8090/api/v1`. Requests with bodies use JSON. Use an integer number of **paise** from 1 through 100000000. The browser converts rupees to paise. Use only synthetic credentials.

## Quick API session

Run in Bash or zsh. Choose another handle for each new registration or replace register with login to reuse an account.

```bash
base=http://127.0.0.1:8090/api/v1
token=$(curl -fsS "$base/auth/register" -H 'Content-Type: application/json' \
  -d '{"handle":"ravi_local","fullName":"Ravi Demo","password":"demo-only-789"}' |
  python3 -c 'import sys,json; print(json.load(sys.stdin)["token"])')
curl -fsS "$base/transfers/deposit" -H "Authorization: Bearer $token" \
  -H 'Idempotency-Key: initial-deposit' -H 'Content-Type: application/json' \
  -d '{"amount":50000,"fault":"NORMAL"}'
curl -fsS "$base/transactions?period=monthly" -H "Authorization: Bearer $token"
```

The first bank response can be PENDING. Poll the transaction by ID. Use the same key and payload to retry a command, including after a lost response. Reusing a key with a different operation or inputs yields 409. New commands need new keys containing 1–100 letters, digits, hyphens or underscores.

| Method and route | Input or result |
| --- | --- |
| POST /auth/register | Required `handle`, `fullName` (1–100 nonblank characters), `password`. Optional `email` up to 255 characters. The server assigns a mobile number. |
| POST /auth/login | Password with exactly one of `handle` or `mobile`, e.g. `{"mobile":"9000000001","password":"demo-only-789"}`. |
| GET /wallets/me/balance | total, reserved, available, handle, fullName, mobile and currency |
| GET /bank-account | Signed-in wallet only. Returns `owner` (wallet UUID), `balance` in paise and `account_number` as a unique 15-digit string. |
| POST /wallets/resolve | `{"mobile":"9000000002"}` returns fullName (falls back to handle), handle and mobile for confirmation |
| POST /transfers/p2p | `{"peer":"9000000002","amount":500}` sends ₹5 |
| POST /money-requests | Same body, asks the peer to pay the caller |
| GET /money-requests/incoming or /outgoing | Latest 100 requests for that side |
| POST /money-requests/{id}/accept or /reject | Payer only. Send `{}`. Acceptance returns the payment. |
| POST /money-requests/{id}/cancel | Requester only. Send `{}`. |
| POST /transfers/deposit or /withdrawal | Amount and optional fault. Returns payment ID and current status |
| GET /transactions/{id} | Accessible only to the participants |
| GET /transactions | period, date, limit, before. Includes PENDING and FAILED attempts. |

All routes except registration and login require `Authorization: Bearer <token>`. Financial commands and request decisions also require `Idempotency-Key`. A denied request can return 400 for input, 401 for credentials, 403 for role, 404 for a missing resource or 409 for unavailable funds, conflicting keys or invalid transitions.

History defaults to the current month. Set period to weekly, monthly, quarterly or yearly and optionally pass date as YYYY-MM-DD to select a period in Asia/Kolkata. Weekly periods start Monday and quarters start January, April, July and October. Pages sort by creation time and UUID descending. Pass the last UUID as before and keep the same date and period. The default page size is 25, maximum 100.

## Bank simulator

| Fault | Behaviour |
| --- | --- |
| NORMAL | Apply if funded and notify the wallet |
| DECLINE | Record failure without changing the bank balance |
| DELAY | Wait at least 15 seconds before a final decision |
| TIMEOUT | Commit the decision, delay the first POST response beyond the wallet timeout and suppress notification |
| DUPLICATE | Send the same callback twice |

The internal simulator requires a service token. The wallet sends collection orders to /internal/payments and withdrawal orders to /internal/bank/payouts. GET /internal/operations/{id} provides the recorded outcome. Only the wallet should call these routes in normal use.


### Mobile addressing

Use the recipient's assigned number in place of the example. Send it as a string of ten digits starting with 6–9, without +91 or separators. The authenticated lookup checks the number without moving money. The transfer and request endpoints resolve the number again and also accept the original handle in `peer` for compatibility. Keep the same address and payload on retries. Invalid format returns 400, an unknown wallet returns 404 and targeting yourself returns 409. Bank operations reject a peer.

### Authentication compatibility

Handles start with a lowercase letter and contain 3–32 lowercase letters, digits or underscores. Passwords require at least ten characters and at most 72 UTF-8 bytes. Registration now requires a full name. Both authentication endpoints return the wallet UUID in `id`, plus `handle`, `mobile`, `fullName` and a one-hour bearer `token`. Migrated accounts may have a null fullName before seeding and can still sign in by handle. Money request lists include nullable `requester_name` and `payer_name`. The database summary view has no public API.
