package com.ravi.wallet;

import java.util.*;
import com.ravi.telemetry.Signals;
import static com.ravi.telemetry.SafeJson.Event.*;
import static com.ravi.telemetry.SafeJson.Reason.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.ravi.wallet.PinCodec.Type.*;

@Service
class Pins {
    private final JdbcTemplate db;
    private final PinCodec codec;
    Pins(JdbcTemplate db,@Value("${PIN_PEPPER}") String pepper) {
        this.db=db;
        codec=new PinCodec(pepper);
    }

    record Proof(UUID challengeId,String transactionPin) {
        public String toString() { return "[redacted]"; }
    }
    record Change(PinCodec.Type type,String currentPin,String newPin) {
        public String toString() { return "[redacted]"; }
    }
    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);
    }

    // Called outside the financial transaction. Failed attempts survive rollback.
    void throttle(String scope,int limit) {
        int n=db.queryForObject("""
            insert into pin_rate values(?,floor(extract(epoch from clock_timestamp())/60),1)
            on conflict(scope,slot) do update set attempts=pin_rate.attempts+1 returning attempts
            """,Integer.class,scope);
        if(n>limit) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Too many attempts. Wait a minute.");
    }

    @Scheduled(fixedDelay=60000)
    void cleanup() {
        db.update("delete from pin_rate where slot<floor(extract(epoch from now())/60)-2");
        db.update("delete from payment_challenges where expires<now()-interval '1 day'");
    }

    static void validate(String pin) {
        if(!PinCodec.strong(pin)) throw bad("Choose six digits without common or repeating patterns.");
    }
    void enroll(UUID id,String mpin,String tx) {
        validate(mpin);
        validate(tx);
        if(mpin.equals(tx)) throw bad("Choose two different PINs.");
        db.update("insert into wallet_credentials(wallet_id,mpin_hash,transaction_pin_hash) values(?,?,?)",
                id,codec.encode(id,MPIN,mpin),codec.encode(id,TRANSACTION,tx));
    }

    // This transaction only touches the credential row. Commit lockout counters on rejection.
    @Transactional(noRollbackFor=ResponseStatusException.class)
    public long verify(UUID id,PinCodec.Type type,String pin,String replacement,Long expectedVersion) {
        if(type==null || pin==null || !pin.matches("[0-9]{6}")) throw bad("Enter a six-digit PIN.");
        String prefix=type==MPIN?"mpin":"transaction_pin";
        String hash=prefix+"_hash", failures=prefix+"_failed_attempts", until=prefix+"_locked_until";
        var row=db.queryForMap("select *,clock_timestamp() as checked from wallet_credentials where wallet_id=? for update",id);
        if(expectedVersion!=null && !expectedVersion.equals(row.get("version")))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Sign in again");
        var deadline=(java.sql.Timestamp)row.get(until);
        if(deadline!=null && deadline.after((java.sql.Timestamp)row.get("checked"))) throw locked();
        if(!codec.matches(id,type,pin,(String)row.get(hash))) {
            int n=deadline==null?(int)row.get(failures)+1:1;
            db.update("update wallet_credentials set "+failures+"=?,"+until+
                    "=case when ?=5 then clock_timestamp()+interval '15 minutes' end where wallet_id=?",n,n,id);
            if(n==5) throw locked();
            throw Signals.rejection(type==MPIN ? INVALID_MPIN : INVALID_TRANSACTION_PIN,
                    new ResponseStatusException(type==MPIN && replacement==null?HttpStatus.UNAUTHORIZED:HttpStatus.FORBIDDEN,"Invalid PIN."));
        }
        if(replacement!=null) {
            validate(replacement);
            var other=type==MPIN?TRANSACTION:MPIN;
            if(pin.equals(replacement) || codec.matches(id,other,replacement,
                    (String)row.get(type==MPIN?"transaction_pin_hash":"mpin_hash")))
                throw bad("Choose a PIN different from both existing PINs.");
            db.update("update wallet_credentials set "+hash+"=?,version=version+1 where wallet_id=?",
                    codec.encode(id,type,replacement),id);
        }
        db.update("update wallet_credentials set "+failures+"=0,"+until+"=null where wallet_id=?",id);
        return (long)row.get("version");
    }

    private ResponseStatusException locked() {
        return new ResponseStatusException(HttpStatus.LOCKED,"This PIN is locked for 15 minutes after five failures.");
    }

    Map<String,Object> issue(UUID wallet,long version,String fingerprint) {
        var challenge=db.queryForMap("""
                insert into payment_challenges(id,owner,version,fingerprint)
                values(?,?,?,?) returning id,expires
                """,UUID.randomUUID(),wallet,version,fingerprint);
        Signals.emit(CHALLENGE_ISSUED,null);
        return challenge;
    }

    @Transactional(noRollbackFor=ResponseStatusException.class)
    public void check(UUID wallet,long version,Proof proof) {
        if(proof==null || proof.challengeId()==null) throw bad("Review the transaction and enter your transaction PIN.");
        throttle("tx:"+wallet,60);
        verify(wallet,TRANSACTION,proof.transactionPin(),null,version);
        Signals.emit(TRANSACTION_PIN_VERIFIED,null);
    }

    // Called within the transfer transaction, only for a new idempotency key.
    void consume(UUID wallet,long version,Proof proof,String fingerprint) {
        long current=db.queryForObject("select version from wallet_credentials where wallet_id=? for share",Long.class,wallet);
        if(current!=version || db.update("""
                update payment_challenges set consumed=clock_timestamp()
                where id=? and owner=? and version=? and fingerprint=?
                and consumed is null and expires>clock_timestamp()
                """,proof.challengeId(),wallet,version,fingerprint)!=1)
            throw Signals.rejection(INVALID_APPROVAL,Transfers.conflict("Approval expired, used or changed. Review the payment again."));
        Signals.committed(APPROVAL_CONSUMED,null);
    }
}
