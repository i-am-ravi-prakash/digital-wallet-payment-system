#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose exec -T postgres psql -U wallet -d wallet -v ON_ERROR_STOP=1 <<'SQL'
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
DO $$
BEGIN
  IF EXISTS (
    SELECT 1 FROM users u FULL JOIN wallets w USING(user_id)
    FULL JOIN wallet_balance b USING(wallet_id)
    WHERE u.user_id IS NULL OR w.wallet_id IS NULL OR b.wallet_id IS NULL
       OR available_balance <> total_balance-reserved_balance
       OR total_balance <> coalesce((SELECT sum(delta) FROM ledger_entries WHERE account=w.wallet_id),0)
       OR reserved_balance <> coalesce((SELECT sum(amount) FROM payments p
          WHERE p.owner=w.wallet_id AND kind='WITHDRAWAL' AND state='PENDING'),0)
  ) THEN RAISE EXCEPTION 'Wallet balances disagree with postings or reservations'; END IF;
  IF EXISTS (
    SELECT 1 FROM payments p LEFT JOIN journal j ON j.payment=p.id
    WHERE (p.state='SUCCESS') <> (j.payment IS NOT NULL) OR p.amount<>j.amount
  ) THEN RAISE EXCEPTION 'Incorrect payment posting'; END IF;
  IF EXISTS (
    SELECT 1 FROM requests r LEFT JOIN payments p ON p.request_id=r.id
    WHERE (r.state='ACCEPTED') <> (p.id IS NOT NULL)
       OR p.amount<>r.amount OR p.owner<>r.payer OR p.peer<>r.requester
  ) THEN RAISE EXCEPTION 'Payment request does not match its transfer'; END IF;
END $$;
SELECT count(*) AS ledger_legs, coalesce(sum(delta),0) AS net_including_clearing FROM ledger_entries;
COMMIT;
SQL
