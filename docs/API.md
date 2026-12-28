# Wallet API

Base URL is `http://127.0.0.1:8090/api/v1`. Requests with bodies use JSON. Use an integer number of **paise** from 1 through 100000000. The browser converts rupees to paise. Use only synthetic credentials.

## Quick API session

The [acceptance script](../scripts/acceptance.py) exercises the complete flow with test identities. Use six-digit strings, including any leading zeros. Keep PINs out of URLs, logs and shell history.

1. Register with `fullName`, optional `email`, `mpin` and `transactionPin`. Save the assigned mobile number. Sign in again with `mobile` and `mpin`.
2. To add ₹500, POST `{"amount":50000}` to `/authorizations/deposit` with your bearer token. This returns an `id` and `expires` timestamp.
3. Within 60 seconds POST the same instruction to `/transfers/deposit` with a unique Idempotency-Key header and an additional `proof` object containing `challengeId` and `transactionPin`. The PIN belongs to the signed-in wallet.
4. For withdrawal, P2P and money requests, use `/authorizations/withdrawal`, `/authorizations/p2p` or `/authorizations/request` and the same approval structure. Include the peer mobile number in both review and final instructions where applicable.
5. For acceptance, POST `{}` to `/money-requests/{id}/challenge` and submit the proof directly as the body of `/money-requests/{id}/accept`. The request supplies the recipient and amount.

The first bank response can be PENDING. Poll the transaction by ID. Use the same key and payload to retry a command, including after a lost response. Reusing a key with a different operation or inputs yields 409. New commands need new keys containing 1–100 letters, digits, hyphens or underscores.

| Method and route | Input or result |
| --- | --- |
| POST /auth/register | Required `fullName` (1–100 nonblank characters), `mpin`, `transactionPin`. Optional `email` up to 255 characters. The server assigns a mobile number. |
| POST /auth/login | Assigned `mobile` and `mpin`. |
| POST /pins/change | `type` (MPIN or TRANSACTION), `currentPin`, `newPin`. Reauthenticate after success. |
| GET /wallets/me/balance | total, reserved, available, fullName, email (optional), mobile and currency |
| GET /bank-account | Signed-in wallet only. Returns `owner` (wallet UUID), `balance` in paise and `account_number` as a unique 15-digit string. |
| POST /wallets/resolve | `{"mobile":"9000000002"}` returns fullName (falls back to the mobile number) and mobile for confirmation |
| POST /transfers/p2p | Peer mobile, amount and proof |
| POST /money-requests | Same body, asks the peer to pay the caller |
| GET /money-requests/incoming or /outgoing | Latest 100 requests for that side |
| POST /money-requests/{id}/accept or /reject | Payer only. Send proof for acceptance, `{}` for rejection. |
| POST /money-requests/{id}/cancel | Requester only. Send `{}`. |
| POST /transfers/deposit or /withdrawal | Amount, proof and optional fault. Returns payment ID and current status |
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

Use the recipient's assigned number in place of the example. Send it as a string of ten digits starting with 6–9, without +91 or separators. The authenticated lookup checks the number without moving money. The transfer and request endpoints resolve the number again and require the mobile number in `peer`. Keep the same address and payload on retries. Invalid format returns 400, an unknown wallet returns 404 and targeting yourself returns 409. Bank operations reject a peer.

### Mobile sign-in

Both PINs must be different. Common PINs and repeating patterns are rejected. Both authentication endpoints return the wallet UUID in `id`, plus `mobile`, `fullName` and a one-hour bearer `token`. The server generates a private random handle for each new customer. Sending a handle to either endpoint returns 400. Existing customers sign in using their assigned mobile number and MPIN from the migration file.

Transaction responses use the counterparty display name in `peer`. Request lists return `requester_name` and `payer_name`. A missing display name falls back to the mobile number. The database summary view has no public API.

### Simulator credits

History displays an operator-issued `SIMULATOR_CREDIT` as a ₹1,000 credit from simulator clearing. It has no bank operation. Customers cannot initiate it through the API. The database enforces one per wallet. Registration still starts at ₹0.
