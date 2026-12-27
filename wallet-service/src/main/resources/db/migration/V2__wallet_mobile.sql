-- Synthetic wallet aliases only. A volatile default also assigns a distinct
-- value to each existing row during this migration.
CREATE SEQUENCE wallet_mobile_seq AS bigint
    START WITH 9000000001 MAXVALUE 9999999999 NO CYCLE;

ALTER TABLE wallets ADD COLUMN mobile varchar(10)
    DEFAULT nextval('wallet_mobile_seq')::text NOT NULL UNIQUE
    CHECK (mobile ~ '^[6-9][0-9]{9}$');

ALTER SEQUENCE wallet_mobile_seq OWNED BY wallets.mobile;
