# Simulator credentials

Use fictional credentials only. The two PINs separate sign-in from payment approval. Both are knowledge factors. This local HTTP application does not provide MFA, device binding or production-grade payment security.

## Upgrade a populated V3 installation once

Fresh installations use the standard start script without staging. For V3, keep the original Docker volume and .env. First run the following commands from the project root with Docker running, Java 21, Python 3 and unzip installed. Keep both database dumps private.

```bash
set -e
umask 077
./scripts/setup.sh
./mvnw -B -ntp verify
docker compose stop wallet gateway
mkdir -p .local
mkdir .local/pre-pins
for db in wallet bank; do
  docker compose exec -T postgres pg_dump -U "$db" -d "$db" -Fc > ".local/pre-pins/$db.dump"
  docker compose exec -T postgres pg_restore -l < ".local/pre-pins/$db.dump" > /dev/null
done
./scripts/prepare-pins.sh
./scripts/stage-pins.sh
./scripts/start.sh
./scripts/check-ledger.sh
```

The offline helper creates `.local/pin-upgrade/wallet-pins.csv` once with name, mobile, MPIN and transaction PIN. It verifies each hash before marking the batch ready. Hold onto this file but never share it. Changes made in Account do not update this initial credential file. Keep backups encrypted outside Git. Do not regenerate the PIN pepper in .env. Losing it prevents verification.

Only wallet IDs and hashes enter the staging table. Flyway checks every wallet before retiring passwords and removing staging data transactionally. If a check fails, keep the backups and fix the mismatch before restarting. Compare all original non-credential records with an isolated restore before allowing new writes. Rollback after V4 requires the previous application version and matching V3 data. Restore into a separate volume first and reconcile any newer payments before switching over.

## Behaviour

- HMAC-SHA256 uses a separate random secret, wallet UUID and PIN type before salted BCrypt at cost 10. Database snapshots made by the explorer redact the hashes.
- Each PIN has a separate database-backed failure counter and lock deadline. Five failed six-digit guesses lock that PIN for 15 minutes. Row locks serialize checks, including concurrent failures. Successful verification resets its counter. Changing either PIN increments a credential version checked against bearer tokens and authorizations.
- Per-minute limits are 180 POSTs per direct client IP, 30 logins per mobile, 15 PIN changes per wallet, 60 challenges and 60 transaction verifications per wallet. A proxy or Docker networking may group multiple clients under one IP. The seed helper waits after HTTP 429.
- The API issues an expiring challenge bound to owner, credential version, operation, amount, recipient and simulated fault. Request acceptance binds the request ID, requester and amount. The financial transaction consumes the matching unexpired challenge atomically with the payment or request. A rollback also rolls back consumption. A same-key retry with the same instruction and a valid PIN returns the prior result. A second key cannot reuse a consumed challenge.
- Wrong approval PINs return 403, invalid sign-in returns 401, a locked PIN returns 423, throttling returns 429 and a stale or mismatched approval returns 409. Request a new challenge to retry an expired approval. Keep the original idempotency key after uncertain network outcomes.
