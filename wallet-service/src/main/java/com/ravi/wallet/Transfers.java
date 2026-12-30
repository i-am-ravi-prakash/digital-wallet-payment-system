package com.ravi.wallet;

import com.ravi.telemetry.*;
import static com.ravi.telemetry.SafeJson.Event.*;
import static com.ravi.telemetry.SafeJson.Reason.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class Transfers {
    static final long MAX = 100_000_000;
    final JdbcTemplate db;
    private final Pins pins;
    Transfers(JdbcTemplate db,Pins pins) { this.db=db; this.pins=pins; }

    static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT,reason);
    }

    // This insert waits for a concurrent writer. A failed command rolls back the key too.
    private UUID once(UUID user,String key,String fingerprint,java.util.function.Consumer<UUID> action) {
        if(!key.matches("[a-zA-Z0-9_-]{1,100}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid Idempotency-Key");
        UUID result=UUID.randomUUID();
        if(db.update("insert into commands values(?,?,?,?) on conflict do nothing",user,key,fingerprint,result)==1) {
            action.accept(result);
            return result;
        }
        var prior=db.queryForMap("select fingerprint,result from commands where owner=? and key=?",user,key);
        if(!fingerprint.equals(prior.get("fingerprint"))) throw Signals.rejection(IDEMPOTENCY_CONFLICT,conflict("Key reused with different input"));
        Signals.committed(COMMAND_REPLAYED,null);
        return (UUID)prior.get("result");
    }

    record Recipient(UUID id,String name) {}

    Recipient recipient(UUID user,String address) {
        var matches=db.query("""
                select wallet_id,coalesce(full_name,mobile_number) as name
                from users u join wallets w using(user_id)
                where mobile_number=? and u.status='ACTIVE' and w.status='ACTIVE'
                """,(rs,n)->new Recipient(rs.getObject("wallet_id",UUID.class),
                        rs.getString("name")),address);
        if(matches.isEmpty()) throw Signals.rejection(RECIPIENT_NOT_FOUND,new ResponseStatusException(HttpStatus.NOT_FOUND,"No wallet found for this recipient"));
        var recipient=matches.getFirst();
        if(user.equals(recipient.id())) throw Signals.rejection(SELF_TRANSFER,conflict("Choose another wallet"));
        return recipient;
    }

    private void requireActive(UUID first,UUID second) {
        var active=db.queryForList("""
                select wallet_id from wallets w join users u using(user_id)
                where wallet_id in (?,?) and u.status='ACTIVE' and w.status='ACTIVE'
                order by wallet_id for share of w,u
                """,UUID.class,first,second);
        if(active.size()!=(first.equals(second)?1:2)) throw Signals.rejection(WALLET_UNAVAILABLE,conflict("Wallet unavailable"));
    }

    String fingerprint(Api.Kind kind,Api.Instruction input) {
        boolean peerPayment=kind==Api.Kind.P2P || kind==Api.Kind.REQUEST;
        if(peerPayment != (input.peer()!=null) || (peerPayment && input.fault()!=Api.Fault.NORMAL))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Peer required only for P2P and requests. Faults are bank-only.");
        return kind+"|"+input.amount()+"|"+input.peer()+"|"+input.fault();
    }

    String binding(UUID user,String fingerprint,Api.Instruction input) {
        return fingerprint+"|"+(input.peer()==null?user:recipient(user,input.peer()).id());
    }

    String requestBinding(UUID payer,UUID id) {
        var matches=db.queryForList("select requester,amount from requests where id=? and payer=?",id,payer);
        if(matches.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Not authorized for this request");
        var row=matches.getFirst();
        return "accept|"+id+"|"+row.get("requester")+"|"+row.get("amount");
    }

    @Transactional
    public UUID initiate(UUID user,String key,Api.Kind kind,Api.Instruction input,long version) {
        String fingerprint=fingerprint(kind,input);
        return once(user,key,fingerprint,id->{
            UUID peer=input.peer()==null?null:recipient(user,input.peer()).id();
            pins.consume(user,version,input.proof(),fingerprint+"|"+(peer==null?user:peer));
            if(peer!=null) {
                if(kind==Api.Kind.REQUEST) {
                    requireActive(user,peer);
                    db.update("insert into requests(id,requester,payer,amount) values(?,?,?,?)",id,user,peer,input.amount());
                    Signals.committed(REQUEST_CREATED,null);
                } else send(id,user,peer,input.amount(),null);
            } else {
                requireActive(user,user);
                if(kind==Api.Kind.WITHDRAWAL && db.update("""
                        update wallet_balance set reserved_balance=reserved_balance+? where wallet_id=? and available_balance>=?
                        """,input.amount(),user,input.amount())==0) throw Signals.rejection(INSUFFICIENT_FUNDS,conflict("Insufficient available funds"));
                db.update("insert into payments(id,owner,kind,amount,state,fault,correlation_id) values(?,?,?,?,'PENDING',?,?)",
                        id,user,kind.name(),input.amount(),input.fault().name(),Correlation.current());
                if(kind==Api.Kind.WITHDRAWAL) Signals.committed(FUNDS_RESERVED,id);
                Signals.committed(PAYMENT_SUBMITTED,id);
            }
        });
    }

    private void send(UUID id,UUID from,UUID to,long amount,UUID request) {
        // Canonical locking order also covers simultaneous opposite-direction transfers.
        requireActive(from,to);
        if(db.queryForList("""
                select wallet_id from wallet_balance where wallet_id in (?,?)
                order by wallet_id for no key update
                """,from,to).size()!=2) throw conflict("Balance unavailable");
        Signals.committed(BALANCES_LOCKED,id);
        if(db.update("update wallet_balance set total_balance=total_balance-? where wallet_id=? and available_balance>=?",amount,from,amount)==0)
            throw Signals.rejection(INSUFFICIENT_FUNDS,conflict("Insufficient available funds"));
        db.update("update wallet_balance set total_balance=total_balance+? where wallet_id=?",amount,to);
        db.update("insert into payments(id,owner,peer,amount,kind,state,request_id,correlation_id) values(?,?,?,?,'P2P','SUCCESS',?,?)",
                id,from,to,amount,request,Correlation.current());
        Signals.committed(WALLET_DEBITED,id);
        Signals.committed(WALLET_CREDITED,id);
        PaymentTelemetry.outcome(Api.Kind.P2P,true,id);
    }

    @Transactional
    public UUID decide(UUID user,String key,UUID request,String action,Pins.Proof proof,long version) {
        return once(user,key,action+"|"+request,id->{
            var rows=db.queryForList("select * from requests where id=? for update",request);
            if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Request missing");
            var r=rows.getFirst();
            if(!user.equals(r.get(action.equals("cancel")?"requester":"payer")))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Not authorized for this request");
            if(action.equals("accept")) pins.consume(user,version,proof,requestBinding(user,request));
            String target=switch(action) {
                case "accept" -> "ACCEPTED";
                case "reject" -> "REJECTED";
                case "cancel" -> "CANCELLED";
                default -> throw new IllegalArgumentException();
            };
            if(db.update("update requests set state=? where id=? and state='PENDING' and expires>clock_timestamp()",
                    target,request)==0) throw conflict("Request already decided or expired");
            Signals.committed(REQUEST_DECIDED,null);
            if(action.equals("accept")) send(id,user,(UUID)r.get("requester"),(long)r.get("amount"),request);
        });
    }

    @Scheduled(fixedDelay=10000)
    void expire() {
        db.update("update requests set state='EXPIRED' where state='PENDING' and expires<=now()");
    }
}
