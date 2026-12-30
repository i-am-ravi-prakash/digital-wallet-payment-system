package com.ravi.wallet;

import com.ravi.telemetry.*;
import static com.ravi.telemetry.SafeJson.Event.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class BankWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final RestClient bank;
    private final String secret;

    BankWorker(JdbcTemplate db,TransactionTemplate tx,@Value("${SERVICE_TOKEN}") String token) {
        this.db=db;
        this.tx=tx;
        secret=token;
        if(token.length()<32) throw new IllegalArgumentException("Service token too short");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(1));
        factory.setReadTimeout(Duration.ofSeconds(2));
        bank=RestClient.builder().baseUrl("http://gateway:8091/internal")
                .requestFactory(factory).requestInterceptor((request,body,next)->{
                    request.getHeaders().set(Correlation.HEADER,Correlation.current().toString());
                    return next.execute(request,body);
                }).defaultHeader("X-Service-Token",token).build();
    }

    @io.swagger.v3.oas.annotations.security.SecurityRequirement(name="walletToken")
    @GetMapping("/api/v1/bank-account")
    Object account(@RequestAttribute UUID user) {
        try {
            return bank.get().uri("/bank/accounts/{user}",user).retrieve().body(Map.class);
        } catch(RestClientException e) { throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Bank unavailable"); }
    }

    // A callback only wakes the reconciler. The gateway status API is authoritative.
    @io.swagger.v3.oas.annotations.Hidden
    @PostMapping("/internal/bank-events/{id}")
    void callback(@RequestHeader("X-Service-Token") String token,@PathVariable UUID id) {
        if(!secret.equals(token)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        db.update("update payments set retry_at=now() where id=? and state='PENDING'",id);
    }

    record Result(UUID id, UUID owner, long amount,String kind,String fault,String state) {}

    @Scheduled(fixedDelay=450)
    void advance() {
        var jobs=db.queryForList("""
                with job as (
                    select id from payments where state='PENDING' and retry_at<=now()
                    order by retry_at for update skip locked limit 1
                )
                update payments p set attempts=attempts+1,
                  retry_at=now()+least(30,3+attempts*2)*interval '1 second'
                from job where p.id=job.id returning p.*
                """);
        for(var job:jobs) {
            UUID id=(UUID)job.get("id");
            try (var scope=new Correlation(Objects.toString(job.get("correlation_id"),null),id)) {
                PaymentTelemetry.type(Api.Kind.valueOf(job.get("kind").toString()));
                try {
                    Result result;
                    try {
                        result=bank.get().uri("/operations/{id}",id).retrieve().body(Result.class);
                    } catch(HttpClientErrorException.NotFound missing) {
                        String path=job.get("kind").equals("DEPOSIT")?"/payments":"/bank/payouts";
                        result=bank.post().uri(path).body(Map.of("id",id,"owner",job.get("owner"),
                                "amount",job.get("amount"),"fault",job.get("fault"))).retrieve().body(Result.class);
                    }
                    if(result==null || !id.equals(result.id) || !job.get("owner").equals(result.owner)
                            || !job.get("kind").equals(result.kind) || !job.get("amount").equals(result.amount)
                            || !job.get("fault").equals(result.fault) || !Set.of("SUCCESS","FAILED").contains(result.state))
                        continue;
                    var confirmed=result;
                    tx.executeWithoutResult(s->settle(confirmed));
                } catch(RestClientException unavailable) {
                    // The bank may have accepted the instruction. Keep the hold until a definitive response.
                    Signals.emit(BANK_RETRY,unavailable);
                }
            }
        }
    }

    private void settle(Result r) {
        if(db.update("update payments set state=? where id=? and state='PENDING'",r.state,r.id)==0) return;
        long posted=r.state.equals("SUCCESS")?r.amount:0;
        int changed=r.kind.equals("WITHDRAWAL")
                ? db.update("""
                        update wallet_balance set total_balance=total_balance-?,reserved_balance=reserved_balance-?
                        where wallet_id=?
                        """,posted,r.amount,r.owner)
                : db.update("update wallet_balance set total_balance=total_balance+? where wallet_id=?",posted,r.owner);
        if(changed!=1) throw new IllegalStateException("Missing balance during bank settlement");
        if(r.kind.equals("WITHDRAWAL")) Signals.committed(RESERVATION_RELEASED,r.id);
        if(posted>0) Signals.committed(r.kind.equals("WITHDRAWAL")?WALLET_DEBITED:WALLET_CREDITED,r.id);
        PaymentTelemetry.outcome(Api.Kind.valueOf(r.kind),r.state.equals("SUCCESS"),r.id);
    }
}
