CREATE TABLE wallets (
  id uuid PRIMARY KEY,
  handle varchar(32) NOT NULL UNIQUE,
  password_hash text NOT NULL,
  total bigint NOT NULL DEFAULT 0,
  reserved bigint NOT NULL DEFAULT 0 CHECK(reserved >= 0 AND total >= reserved)
);
CREATE TABLE commands (
  owner uuid NOT NULL REFERENCES wallets,
  key text NOT NULL,
  fingerprint text NOT NULL,
  result uuid NOT NULL,
  PRIMARY KEY(owner,key)
);
CREATE TABLE requests (
  id uuid PRIMARY KEY,
  requester uuid NOT NULL REFERENCES wallets,
  payer uuid NOT NULL REFERENCES wallets CHECK(payer <> requester),
  amount bigint NOT NULL CHECK(amount > 0),
  state text NOT NULL DEFAULT 'PENDING' CHECK(state IN ('PENDING','ACCEPTED','REJECTED','CANCELLED','EXPIRED')),
  created timestamptz NOT NULL DEFAULT now(),
  expires timestamptz NOT NULL DEFAULT now()+interval '7 days'
);
CREATE INDEX incoming ON requests(payer,created DESC);
CREATE INDEX outgoing ON requests(requester,created DESC);
CREATE TABLE payments (
  id uuid PRIMARY KEY,
  owner uuid NOT NULL REFERENCES wallets,
  peer uuid REFERENCES wallets CHECK(peer<>owner),
  kind text NOT NULL CHECK(kind IN ('P2P','DEPOSIT','WITHDRAWAL')),
  amount bigint NOT NULL CHECK(amount > 0),
  state text NOT NULL CHECK(state IN ('PENDING','SUCCESS','FAILED')),
  fault text NOT NULL DEFAULT 'NORMAL',
  request_id uuid UNIQUE REFERENCES requests,
  created timestamptz NOT NULL DEFAULT now(),
  retry_at timestamptz NOT NULL DEFAULT now(),
  attempts integer NOT NULL DEFAULT 0,
  CHECK ((kind='P2P')=(peer IS NOT NULL))
);
CREATE INDEX sent ON payments(owner,created DESC,id DESC);
CREATE INDEX received ON payments(peer,created DESC,id DESC);
CREATE INDEX pending ON payments(retry_at) WHERE state='PENDING';

-- One append-only posting holds both legs. NULL denotes the external clearing account.
CREATE TABLE journal (
  payment uuid PRIMARY KEY REFERENCES payments,
  debit uuid REFERENCES wallets,
  credit uuid REFERENCES wallets,
  amount bigint NOT NULL CHECK(amount>0),
  posted timestamptz NOT NULL DEFAULT now(),
  CHECK (debit IS DISTINCT FROM credit)
);
CREATE VIEW ledger_entries AS
 SELECT payment,debit AS account,-amount AS delta,posted FROM journal
 UNION ALL SELECT payment,credit,amount,posted FROM journal;
CREATE FUNCTION immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Append-only records'; END $$;
CREATE TRIGGER immutable_post BEFORE UPDATE OR DELETE ON journal FOR EACH ROW EXECUTE FUNCTION immutable();
CREATE TABLE audit (
  seq bigserial PRIMARY KEY, entity uuid NOT NULL, category text NOT NULL,
  state text NOT NULL, recorded timestamptz NOT NULL DEFAULT now()
);
CREATE TRIGGER immutable_audit BEFORE UPDATE OR DELETE ON audit FOR EACH ROW EXECUTE FUNCTION immutable();
CREATE TABLE outbox (id uuid PRIMARY KEY, sent boolean NOT NULL DEFAULT false, created timestamptz DEFAULT now());
CREATE INDEX unsent ON outbox(created) WHERE NOT sent;
CREATE TABLE inbox (id uuid PRIMARY KEY, received timestamptz DEFAULT now());
CREATE FUNCTION record_state() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO audit(entity,category,state) VALUES(NEW.id,TG_TABLE_NAME,NEW.state);
  IF TG_TABLE_NAME='payments' AND NEW.state IN ('SUCCESS','FAILED') THEN
    INSERT INTO outbox(id) VALUES(NEW.id);
    IF NEW.state='SUCCESS' THEN
      INSERT INTO journal(payment,debit,credit,amount) VALUES(NEW.id,
        CASE WHEN NEW.kind<>'DEPOSIT' THEN NEW.owner END,
        CASE WHEN NEW.kind='DEPOSIT' THEN NEW.owner ELSE NEW.peer END,NEW.amount);
    END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER audit_payment AFTER INSERT OR UPDATE OF state ON payments FOR EACH ROW EXECUTE FUNCTION record_state();
CREATE TRIGGER audit_request AFTER INSERT OR UPDATE OF state ON requests FOR EACH ROW EXECUTE FUNCTION record_state();
