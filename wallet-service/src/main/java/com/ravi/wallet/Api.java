package com.ravi.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.time.temporal.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@io.swagger.v3.oas.annotations.security.SecurityRequirement(name="walletToken")
@RestController
@RequestMapping("/api/v1")
class Api {
    enum Kind { P2P, DEPOSIT, WITHDRAWAL, REQUEST }
    enum Fault { NORMAL, DECLINE, TIMEOUT, DELAY, DUPLICATE }
    static final String MOBILE="[6-9][0-9]{9}";
    record MobileLookup(@NotNull @Pattern(regexp=MOBILE) String mobile) {}
    record Instruction(@Min(1) @Max(Transfers.MAX) long amount,
                       @Pattern(regexp=MOBILE) String peer, Fault fault, Pins.Proof proof) {
        Instruction { if(fault==null) fault=Fault.NORMAL; }
    }
    private final Transfers transfers;
    private final JdbcTemplate db;

    private final Pins pins;
    Api(Transfers transfers,JdbcTemplate db,Pins pins) { this.pins=pins; this.transfers=transfers; this.db=db; }

    @GetMapping("/wallets/me/balance")
    Map<String,Object> balance(@RequestAttribute UUID user) {
        return db.queryForMap("""
                select full_name as "fullName",email,mobile_number as mobile,currency,
                       total_balance as total,reserved_balance as reserved,available_balance as available
                from wallets join users using(user_id) join wallet_balance using(wallet_id)
                where wallet_id=?
                """,user);
    }

    @PostMapping("/wallets/resolve")
    Object resolve(@RequestAttribute UUID user,@RequestBody @Valid MobileLookup input) {
        var recipient=transfers.recipient(user,input.mobile());
        com.ravi.telemetry.Signals.emit(com.ravi.telemetry.SafeJson.Event.RECIPIENT_RESOLVED,null);
        return Map.of("mobile",input.mobile(),"fullName",recipient.name());
    }

    @PostMapping("/authorizations/{type:p2p|deposit|withdrawal|request}")
    Object challenge(@RequestAttribute UUID user,@RequestAttribute long version,
                     @PathVariable String type,@RequestBody @Valid Instruction input) {
        pins.throttle("review:"+user,60);
        Kind kind=Kind.valueOf(type.toUpperCase(Locale.ROOT));
        PaymentTelemetry.type(kind);
        String fingerprint=transfers.fingerprint(kind,input);
        return pins.issue(user,version,transfers.binding(user,fingerprint,input));
    }

    @PostMapping("/money-requests/{id}/challenge")
    Object acceptChallenge(@RequestAttribute UUID user,@RequestAttribute long version,@PathVariable UUID id) {
        pins.throttle("review:"+user,60);
        PaymentTelemetry.type(Kind.P2P);
        return pins.issue(user,version,transfers.requestBinding(user,id));
    }

    @PostMapping("/transfers/{type:p2p|deposit|withdrawal}")
    Object transfer(@RequestAttribute UUID user,@RequestAttribute long version,
                    @RequestHeader("Idempotency-Key") String key,
                    @PathVariable String type,@RequestBody @Valid Instruction input) {
        Kind kind=Kind.valueOf(type.toUpperCase(Locale.ROOT));
        PaymentTelemetry.type(kind);
        pins.check(user,version,input.proof());
        var id=transfers.initiate(user,key,kind,input,version);
        return detail(user,id);
    }

    @PostMapping("/money-requests")
    Object request(@RequestAttribute UUID user,@RequestAttribute long version,
                   @RequestHeader("Idempotency-Key") String key,@RequestBody @Valid Instruction input) {
        PaymentTelemetry.type(Kind.REQUEST);
        pins.check(user,version,input.proof());
        return Map.of("id",transfers.initiate(user,key,Kind.REQUEST,input,version));
    }

    @PostMapping("/money-requests/{id}/{action:accept|reject|cancel}")
    Object decide(@RequestAttribute UUID user,@RequestAttribute long version,
                  @RequestHeader("Idempotency-Key") String key,@PathVariable UUID id,@PathVariable String action,
                  @RequestBody(required=false) Pins.Proof proof) {
        PaymentTelemetry.type(action.equals("accept")?Kind.P2P:Kind.REQUEST);
        if(action.equals("accept")) pins.check(user,version,proof);
        UUID result=transfers.decide(user,key,id,action,proof,version);
        return action.equals("accept") ? detail(user,result) : Map.of("id",id);
    }

    @GetMapping("/money-requests/{side:incoming|outgoing}")
    Object requests(@RequestAttribute UUID user,@PathVariable String side) {
        String match=side.equals("incoming") ? "r.payer" : "r.requester";
        return db.queryForList("""
                select r.id,coalesce(a.full_name,a.mobile_number) requester_name,
                       coalesce(b.full_name,b.mobile_number) payer_name,r.amount,r.state,r.created,r.expires
                from requests r
                join wallets wa on wa.wallet_id=r.requester join users a on a.user_id=wa.user_id
                join wallets wb on wb.wallet_id=r.payer join users b on b.user_id=wb.user_id
                where %s=? order by r.created desc limit 100
                """.formatted(match),user);
    }

    static final String READ="""
            select p.id,p.kind,p.amount,p.state,p.created,p.request_id,
                case when p.peer=? or kind in ('DEPOSIT','SIMULATOR_CREDIT') then 'CREDIT' else 'DEBIT' end direction,
                case when p.peer=? then coalesce(a.full_name,a.mobile_number) else coalesce(b.full_name,b.mobile_number) end peer, i.received as receipt
            from payments p
            join wallets wa on wa.wallet_id=p.owner join users a on a.user_id=wa.user_id
            left join wallets wb on wb.wallet_id=p.peer left join users b on b.user_id=wb.user_id
            left join inbox i on i.id=p.id
            where (p.owner=? or p.peer=?)
            """;

    @GetMapping("/transactions/{id}")
    Object detail(@RequestAttribute UUID user,@PathVariable UUID id) {
        var rows=db.queryForList(READ+" and p.id=?",user,user,user,user,id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Payment missing");
        return rows.getFirst();
    }

    static LocalDate start(LocalDate date,String period) {
        return switch(period) {
            case "weekly" -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case "monthly" -> date.withDayOfMonth(1);
            case "quarterly" -> date.withDayOfMonth(1).minusMonths((date.getMonthValue()-1)%3);
            case "yearly" -> date.withDayOfYear(1);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid period");
        };
    }

    @GetMapping("/transactions")
    Object history(@RequestAttribute UUID user,@RequestParam(defaultValue="monthly") String period,
                   @RequestParam(required=false) LocalDate date,@RequestParam(required=false) UUID before,
                   @RequestParam(defaultValue="25") int limit) {
        if(limit<1 || limit>100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Limit must be 1–100");
        ZoneId zone=ZoneId.of("Asia/Kolkata");
        LocalDate first=start(date==null?LocalDate.now(zone):date,period);
        LocalDate end=switch(period) {
            case "weekly" -> first.plusWeeks(1);
            case "monthly" -> first.plusMonths(1);
            case "quarterly" -> first.plusMonths(3);
            default -> first.plusYears(1);
        };
        var params=new ArrayList<Object>(List.of(user,user,user,user,first.atStartOfDay(zone).toOffsetDateTime(),
                end.atStartOfDay(zone).toOffsetDateTime()));
        String sql=READ+" and p.created>=? and p.created<?";
        if(before!=null) {
            sql+=" and (p.created,p.id)<(select created,id from payments where id=? and (owner=? or peer=?))";
            params.addAll(List.of(before,user,user));
        }
        params.add(limit);
        return db.queryForList(sql+" order by p.created desc,p.id desc limit ?",params.toArray());
    }
}
