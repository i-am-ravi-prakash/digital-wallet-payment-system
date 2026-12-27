package com.ravi.wallet;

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
    Transfers(JdbcTemplate db) { this.db=db; }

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
        if(!fingerprint.equals(prior.get("fingerprint"))) throw conflict("Key reused with different input");
        return (UUID)prior.get("result");
    }

    record Recipient(UUID id,String handle) {}

    Recipient recipient(UUID user,String address) {
        String sql=address.matches(Api.MOBILE)
                ? "select id,handle from wallets where mobile=?"
                : "select id,handle from wallets where handle=?";
        var matches=db.query(sql,(rs,n)->new Recipient(rs.getObject("id",UUID.class),rs.getString("handle")),address);
        if(matches.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"No wallet found for this recipient");
        var recipient=matches.getFirst();
        if(user.equals(recipient.id())) throw conflict("Choose another wallet");
        return recipient;
    }

    @Transactional
    public UUID initiate(UUID user,String key,Api.Kind kind,Api.Instruction input) {
        boolean peerPayment=kind==Api.Kind.P2P || kind==Api.Kind.REQUEST;
        if(peerPayment != (input.peer()!=null) || (peerPayment && input.fault()!=Api.Fault.NORMAL))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Peer required only for P2P and requests. Faults are bank-only.");
        return once(user,key,kind+"|"+input.amount()+"|"+input.peer()+"|"+input.fault(),id->{
            if(peerPayment) {
                UUID peer=recipient(user,input.peer()).id();
                if(kind==Api.Kind.REQUEST)
                    db.update("insert into requests(id,requester,payer,amount) values(?,?,?,?)",id,user,peer,input.amount());
                else send(id,user,peer,input.amount(),null);
            } else {
                if(kind==Api.Kind.WITHDRAWAL && db.update("""
                        update wallets set reserved=reserved+? where id=? and total-reserved>=?
                        """,input.amount(),user,input.amount())==0) throw conflict("Insufficient available funds");
                db.update("insert into payments(id,owner,kind,amount,state,fault) values(?,?,?,?,'PENDING',?)",
                        id,user,kind.name(),input.amount(),input.fault().name());
            }
        });
    }

    private void send(UUID id,UUID from,UUID to,long amount,UUID request) {
        // Canonical locking order also covers simultaneous opposite-direction transfers.
        db.queryForList("select id from wallets where id in (?,?) order by id for no key update",from,to);
        if(db.update("update wallets set total=total-? where id=? and total-reserved>=?",amount,from,amount)==0)
            throw conflict("Insufficient available funds");
        db.update("update wallets set total=total+? where id=?",amount,to);
        db.update("insert into payments(id,owner,peer,amount,kind,state,request_id) values(?,?,?,?,'P2P','SUCCESS',?)",
                id,from,to,amount,request);
    }

    @Transactional
    public UUID decide(UUID user,String key,UUID request,String action) {
        return once(user,key,action+"|"+request,id->{
            var rows=db.queryForList("select * from requests where id=? for update",request);
            if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Request missing");
            var r=rows.getFirst();
            if(!user.equals(r.get(action.equals("cancel")?"requester":"payer")))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Not authorized for this request");
            String target=switch(action) {
                case "accept" -> "ACCEPTED";
                case "reject" -> "REJECTED";
                case "cancel" -> "CANCELLED";
                default -> throw new IllegalArgumentException();
            };
            if(db.update("update requests set state=? where id=? and state='PENDING' and expires>clock_timestamp()",
                    target,request)==0) throw conflict("Request already decided or expired");
            if(action.equals("accept")) send(id,user,(UUID)r.get("requester"),(long)r.get("amount"),request);
        });
    }

    @Scheduled(fixedDelay=10000)
    void expire() {
        db.update("update requests set state='EXPIRED' where state='PENDING' and expires<=now()");
    }
}
