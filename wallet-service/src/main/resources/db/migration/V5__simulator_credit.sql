-- Support an operator-issued, one-time simulator credit. Registration stays unfunded.
ALTER TABLE payments DROP CONSTRAINT payments_kind_check,
    ADD CONSTRAINT payments_kind_check CHECK(kind IN ('P2P','DEPOSIT','WITHDRAWAL','SIMULATOR_CREDIT')),
    ADD CONSTRAINT simulator_credit_final CHECK(kind <> 'SIMULATOR_CREDIT' OR
        (state='SUCCESS' AND request_id IS NULL AND amount=100000 AND fault='NORMAL'));
CREATE UNIQUE INDEX one_simulator_credit ON payments(owner) WHERE kind='SIMULATOR_CREDIT';

-- Credit from simulator clearing. No bank operation or customer debit.
CREATE OR REPLACE FUNCTION record_state() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO audit(entity,category,state) VALUES(NEW.id,TG_TABLE_NAME,NEW.state);
  IF TG_TABLE_NAME='payments' AND NEW.state IN ('SUCCESS','FAILED') THEN
    INSERT INTO outbox(id) VALUES(NEW.id);
    IF NEW.state='SUCCESS' THEN
      INSERT INTO journal(payment,debit,credit,amount) VALUES(NEW.id,
        CASE WHEN NEW.kind NOT IN ('DEPOSIT','SIMULATOR_CREDIT') THEN NEW.owner END,
        CASE WHEN NEW.kind IN ('DEPOSIT','SIMULATOR_CREDIT') THEN NEW.owner ELSE NEW.peer END,NEW.amount);
    END IF;
  END IF;
  RETURN NEW;
END $$;
