-- Flyway runs this migration in one PostgreSQL transaction. Rename in place so
-- all payment, request, journal and command references retain their original IDs.
ALTER TABLE wallets RENAME COLUMN id TO wallet_id;
ALTER TABLE wallets
    ADD COLUMN user_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    ADD COLUMN wallet_type varchar(12) NOT NULL DEFAULT 'PERSONAL' CHECK (wallet_type IN ('PERSONAL','BUSINESS')),
    ADD COLUMN currency char(3) NOT NULL DEFAULT 'INR' CHECK (currency='INR'),
    ADD COLUMN status varchar(10) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','FROZEN','CLOSED')),
    ADD COLUMN created_at timestamptz,
    ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();

CREATE TABLE users (
    user_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    full_name varchar(100) CHECK (btrim(full_name) <> ''),
    mobile_number varchar(10) NOT NULL UNIQUE DEFAULT nextval('wallet_mobile_seq')::text
        CHECK (mobile_number ~ '^[6-9][0-9]{9}$'),
    email varchar(255),
    handle varchar(32) NOT NULL UNIQUE,
    password_hash text NOT NULL,
    status varchar(10) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','BLOCKED','CLOSED')),
    created_at timestamptz DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER SEQUENCE wallet_mobile_seq OWNED BY users.mobile_number;

-- No names, email addresses or signup times were collected by the old app.
INSERT INTO users(user_id,handle,mobile_number,password_hash,created_at)
SELECT user_id,handle,mobile,password_hash,NULL FROM wallets;

ALTER TABLE wallets
    ALTER COLUMN created_at SET DEFAULT now(),
    ALTER COLUMN user_id DROP DEFAULT,
    ADD FOREIGN KEY (user_id) REFERENCES users(user_id);

CREATE TABLE wallet_balance (
    wallet_id uuid PRIMARY KEY REFERENCES wallets(wallet_id),
    total_balance bigint NOT NULL DEFAULT 0,
    reserved_balance bigint NOT NULL DEFAULT 0,
    available_balance bigint GENERATED ALWAYS AS (total_balance-reserved_balance) STORED,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (reserved_balance >= 0 AND total_balance >= reserved_balance)
);
INSERT INTO wallet_balance(wallet_id,total_balance,reserved_balance)
SELECT wallet_id,total,reserved FROM wallets;

DO $$
BEGIN
    IF EXISTS (
        SELECT wallet_id,handle,mobile,password_hash,total,reserved FROM wallets
        EXCEPT
        SELECT wallet_id,u.handle,mobile_number,u.password_hash,total_balance,reserved_balance
        FROM wallets w JOIN users u USING(user_id) JOIN wallet_balance b USING(wallet_id)
    ) THEN RAISE EXCEPTION 'Customer or balance mismatch during migration'; END IF;
END $$;

ALTER TABLE wallets
    DROP COLUMN handle, DROP COLUMN mobile, DROP COLUMN password_hash,
    DROP COLUMN total, DROP COLUMN reserved;

CREATE FUNCTION touch_updated_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.updated_at = clock_timestamp();
    RETURN NEW;
END $$;
CREATE TRIGGER users_updated BEFORE UPDATE ON users FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
CREATE TRIGGER wallets_updated BEFORE UPDATE ON wallets FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
CREATE TRIGGER balance_updated BEFORE UPDATE ON wallet_balance FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE VIEW wallet_summary AS
SELECT user_id,u.full_name,u.handle,u.mobile_number,u.status AS user_status,
       wallet_id,w.wallet_type,w.currency,w.status AS wallet_status,
       round(b.total_balance/100.0,2) AS total_inr,
       round(b.reserved_balance/100.0,2) AS reserved_inr,
       round(b.available_balance/100.0,2) AS available_inr
FROM users u JOIN wallets w USING(user_id) JOIN wallet_balance b USING(wallet_id);
