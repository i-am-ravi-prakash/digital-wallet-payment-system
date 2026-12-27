CREATE TABLE accounts (
  owner uuid PRIMARY KEY,
  balance bigint NOT NULL DEFAULT 1000000 CHECK (balance >= 0)
);
CREATE TABLE operations (
  id uuid PRIMARY KEY,
  owner uuid NOT NULL REFERENCES accounts,
  kind text NOT NULL CHECK(kind IN ('DEPOSIT','WITHDRAWAL')),
  amount bigint NOT NULL CHECK(amount > 0),
  fault text NOT NULL,
  due timestamptz NOT NULL,
  state text NOT NULL DEFAULT 'PENDING' CHECK(state IN ('PENDING','SUCCESS','FAILED')),
  notified boolean NOT NULL DEFAULT false
);
CREATE INDEX callbacks ON operations(due) WHERE NOT notified;
