-- A fresh installation has no wallets. A populated V3 installation must have
-- a verified, complete hash import before the legacy password column is retired.
CREATE TABLE IF NOT EXISTS pin_import (
    wallet_id uuid PRIMARY KEY, mpin_hash text NOT NULL, transaction_pin_hash text NOT NULL
);
LOCK TABLE wallets IN ACCESS EXCLUSIVE MODE;
CREATE TABLE wallet_credentials (
    wallet_id uuid PRIMARY KEY REFERENCES wallets,
    mpin_hash text NOT NULL CHECK(length(mpin_hash)=60),
    transaction_pin_hash text NOT NULL CHECK(length(transaction_pin_hash)=60),
    mpin_failed_attempts integer NOT NULL DEFAULT 0 CHECK(mpin_failed_attempts BETWEEN 0 AND 5),
    transaction_pin_failed_attempts integer NOT NULL DEFAULT 0 CHECK(transaction_pin_failed_attempts BETWEEN 0 AND 5),
    mpin_locked_until timestamptz,
    transaction_pin_locked_until timestamptz,
    version bigint NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO wallet_credentials(wallet_id,mpin_hash,transaction_pin_hash)
SELECT wallet_id,mpin_hash,transaction_pin_hash FROM pin_import;
DO $$ BEGIN
    IF EXISTS(SELECT 1 FROM wallets LEFT JOIN wallet_credentials c USING(wallet_id) WHERE c.wallet_id IS NULL)
    THEN RAISE EXCEPTION 'Missing PINs. Prepare and stage credentials before V4.'; END IF;
END $$;
DROP TABLE pin_import;
ALTER TABLE users DROP COLUMN password_hash;
CREATE TRIGGER credentials_updated BEFORE UPDATE ON wallet_credentials
    FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE payment_challenges (
    id uuid PRIMARY KEY,
    owner uuid NOT NULL REFERENCES wallets,
    version bigint NOT NULL,
    fingerprint text NOT NULL,
    expires timestamptz NOT NULL DEFAULT clock_timestamp()+interval '60 seconds',
    consumed timestamptz
);
CREATE INDEX challenge_expiry ON payment_challenges(expires);
CREATE TABLE pin_rate (
    scope text NOT NULL, slot bigint NOT NULL, attempts integer NOT NULL,
    PRIMARY KEY(scope,slot)
);
