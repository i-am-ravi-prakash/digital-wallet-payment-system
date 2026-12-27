-- Local identifiers only. Existing rows get their own value when the column is added.
CREATE SEQUENCE bank_account_number_seq AS bigint
    START WITH 810000000000001 MAXVALUE 999999999999999 NO CYCLE;
ALTER TABLE accounts ADD COLUMN account_number varchar(15)
    DEFAULT nextval('bank_account_number_seq')::text NOT NULL UNIQUE
    CHECK (account_number ~ '^[0-9]{15}$');
ALTER SEQUENCE bank_account_number_seq OWNED BY accounts.account_number;
