#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=.local/pin-upgrade
test -f "$out/verified"
{
  cat <<'SQL'
BEGIN;
CREATE TABLE IF NOT EXISTS pin_import(wallet_id uuid PRIMARY KEY,mpin_hash text NOT NULL,transaction_pin_hash text NOT NULL);
DO $$ BEGIN
  IF to_regclass('wallet_credentials') IS NOT NULL THEN RAISE EXCEPTION 'Already migrated'; END IF;
END $$;
TRUNCATE pin_import;
COPY pin_import FROM STDIN;
SQL
  cat "$out/hashes.tsv"
  cat <<'SQL'
\.
DO $$ BEGIN
  IF EXISTS(SELECT 1 FROM wallets w FULL JOIN pin_import i USING(wallet_id)
            WHERE i.wallet_id IS NULL OR w.wallet_id IS NULL)
  THEN RAISE EXCEPTION 'Wallet inventory changed'; END IF;
END $$;
COMMIT;
SQL
} | docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U wallet -d wallet
