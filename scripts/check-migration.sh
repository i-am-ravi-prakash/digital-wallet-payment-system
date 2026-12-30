#!/usr/bin/env bash
# Exercise upgrade of legacy rows and holds without touching public tables.
set -euo pipefail
cd "$(dirname "$0")/.."
{
  echo "BEGIN; CREATE SCHEMA migration_test; SET LOCAL search_path = migration_test;"
  cat wallet-service/src/main/resources/db/migration/V{1,2}__*.sql
  cat <<'SQL'
INSERT INTO wallets(id,handle,password_hash,total,reserved)
VALUES ('00000000-0000-0000-0000-000000000001','legacy','hash_fixture',12500,2500);
INSERT INTO payments(id,owner,amount,kind,state)
SELECT gen_random_uuid(), id, total, 'DEPOSIT','SUCCESS' FROM wallets;
INSERT INTO payments(id,owner,amount,kind,state)
SELECT gen_random_uuid(), id, reserved, 'WITHDRAWAL','PENDING' FROM wallets;
SQL
  cat wallet-service/src/main/resources/db/migration/V3__*.sql
  cat <<'SQL'
DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM wallet_summary s JOIN users u USING(user_id)
    WHERE s.wallet_id='00000000-0000-0000-0000-000000000001'
      AND s.handle='legacy' AND s.full_name IS NULL AND u.password_hash='hash_fixture'
      AND s.mobile_number='9000000001' AND total_inr=125 AND reserved_inr=25 AND available_inr=100
      AND (SELECT count(*) FROM payments WHERE owner=s.wallet_id)=2
      AND (SELECT sum(delta) FROM ledger_entries WHERE account=s.wallet_id)=12500
  ) THEN RAISE EXCEPTION 'Incomplete upgrade'; END IF;
  INSERT INTO users(handle,full_name,password_hash) VALUES ('next_user','New User','test');
  IF (SELECT mobile_number FROM users WHERE handle='next_user') <> '9000000002'
  THEN RAISE EXCEPTION 'Mobile sequence reset'; END IF;
  BEGIN
    UPDATE wallet_balance SET reserved_balance=total_balance+1;
    RAISE EXCEPTION 'Invalid hold allowed';
  EXCEPTION WHEN check_violation THEN NULL;
  END;
END $$;
CREATE TABLE pin_import(wallet_id uuid PRIMARY KEY,mpin_hash text NOT NULL,transaction_pin_hash text NOT NULL);
INSERT INTO pin_import SELECT wallet_id, repeat('a',60),repeat('b',60) FROM wallets;
SQL
  cat wallet-service/src/main/resources/db/migration/V4__*.sql
  cat <<'SQL'
DO $$ BEGIN
  IF (SELECT count(*) FROM wallet_credentials)<>1
     OR EXISTS (SELECT FROM information_schema.columns WHERE table_schema='migration_test'
                AND table_name='users' AND column_name='password_hash')
     OR NOT EXISTS (SELECT FROM wallet_summary WHERE reserved_inr=25 AND available_inr=100)
  THEN RAISE EXCEPTION 'PIN migration mismatch'; END IF;
END $$;
SQL
  cat wallet-service/src/main/resources/db/migration/V{5,6}__*.sql
  cat <<'SQL'
DO $$ DECLARE target uuid; grant_id uuid := gen_random_uuid();
BEGIN
  IF (SELECT count(*) FROM payments WHERE correlation_id IS NULL) <> 2
  THEN RAISE EXCEPTION 'Legacy payment context changed'; END IF;
  SELECT wallet_id INTO target FROM wallets;
  INSERT INTO payments(id,owner,amount,kind,state)
  VALUES(grant_id,target,100000,'SIMULATOR_CREDIT','SUCCESS');
  IF NOT EXISTS(SELECT FROM journal WHERE payment=grant_id AND debit IS NULL
                 AND credit=target AND amount=100000)
     OR NOT EXISTS(SELECT FROM outbox WHERE id=grant_id)
  THEN RAISE EXCEPTION 'Missing credit posting'; END IF;
  BEGIN
    INSERT INTO payments(id,owner,amount,kind,state)
    VALUES(gen_random_uuid(),target,100000,'SIMULATOR_CREDIT','SUCCESS');
    RAISE EXCEPTION 'Duplicate credit allowed';
  EXCEPTION WHEN unique_violation THEN NULL;
  END;
END $$;
ROLLBACK;
SQL
} | docker compose exec -T postgres psql -Xq -U wallet -d wallet -v ON_ERROR_STOP=1
{
  echo "BEGIN; CREATE SCHEMA bank_migration_test; SET LOCAL search_path = bank_migration_test;"
  cat financial-gateway-simulator/src/main/resources/db/migration/V{1,2}__*.sql
  cat <<'SQL'
INSERT INTO accounts(owner) VALUES (gen_random_uuid());
INSERT INTO operations(id,owner,kind,amount,fault,due)
SELECT gen_random_uuid(),owner,'DEPOSIT',123,'NORMAL',now() FROM accounts;
SQL
  cat financial-gateway-simulator/src/main/resources/db/migration/V3__*.sql
  cat <<'SQL'
DO $$
BEGIN
  IF NOT EXISTS(SELECT FROM operations JOIN accounts USING(owner)
    WHERE amount=123 AND state='PENDING' AND correlation_id IS NULL AND length(account_number)=15)
  THEN RAISE EXCEPTION 'Legacy operation lost'; END IF;
END $$;
ROLLBACK;
SQL
} | docker compose exec -T postgres psql -Xq -U bank -d bank -v ON_ERROR_STOP=1
echo "PASS   Bank V3 and wallet V3–V6 migrations and one-time credit, existing balance, hold, payments, mobile sequence and ledger"
