package com.ravi.gateway;

import com.ravi.telemetry.*;
import static com.ravi.telemetry.SafeJson.Event.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.*;
import org.springframework.web.server.ResponseStatusException;

@org.springframework.context.annotation.Import(PublicHealth.class)
@SpringBootApplication
@EnableScheduling
@RestController
@RequestMapping("/internal")
public class Gateway {
    @org.springframework.context.annotation.Bean
    RequestContext requestContext(io.micrometer.core.instrument.MeterRegistry meters) { return new RequestContext(meters); }

    public static void main(String[] args) { SpringApplication.run(Gateway.class, args); }
    enum Fault { NORMAL, DECLINE, DELAY, TIMEOUT, DUPLICATE }
    enum Kind { DEPOSIT, WITHDRAWAL }
    record Order(UUID id, UUID owner, long amount, Fault fault) {}
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final String token;
    private final RestClient callbacks;

    Gateway(JdbcTemplate db, TransactionTemplate tx, @Value("${SERVICE_TOKEN}") String token) {
        this.db = db;
        this.tx = tx;
        this.token = token;
        if (token.length() < 32) throw new IllegalStateException("Missing service token");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(2));
        callbacks = RestClient.builder().requestFactory(factory).baseUrl("http://wallet:8090")
                .requestInterceptor((request,body,next)->{
                    request.getHeaders().set(Correlation.HEADER,Correlation.current().toString());
                    return next.execute(request,body);
                }).defaultHeader("X-Service-Token", token).build();
    }

    @ModelAttribute
    void authenticate(@RequestHeader("X-Service-Token") String key) {
        if (!token.equals(key)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @GetMapping("/bank/accounts/{owner}")
    Map<String,Object> balance(@PathVariable UUID owner) {
        provision(owner);
        return db.queryForMap("select owner,account_number,balance from accounts where owner=?",owner);
    }

    void provision(UUID owner) {
        db.update("""
                insert into accounts(owner)
                select ? where not exists (select 1 from accounts where owner=?)
                on conflict(owner) do nothing
                """,owner,owner);
    }

    @PostMapping("/payments")
    Map<String,Object> collect(@RequestBody Order order) throws InterruptedException {
        return submit(order, Kind.DEPOSIT);
    }

    @PostMapping("/bank/payouts")
    Map<String,Object> payout(@RequestBody Order order) throws InterruptedException {
        return submit(order, Kind.WITHDRAWAL);
    }

    private Map<String,Object> submit(Order order, Kind kind) throws InterruptedException {
        if (order.amount <= 0 || order.amount > 100000000 || order.owner == null || order.id == null || order.fault == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        boolean created = Boolean.TRUE.equals(tx.execute(s -> {
            provision(order.owner);
            int inserted = db.update("""
                insert into operations(id,owner,amount,kind,fault,correlation_id,due)
                values (?,?,?,?,?,?,now()+? * interval '1 second') on conflict do nothing
                """,order.id,order.owner,order.amount,kind.name(),order.fault.name(),Correlation.current(),order.fault == Fault.DELAY ? 15 : 0);
            var op = status(order.id);
            if (!op.get("owner").equals(order.owner) || !op.get("amount").equals(order.amount)
                    || !op.get("kind").equals(kind.name()) || !op.get("fault").equals(order.fault.name()))
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            settle(order.id);
            if (inserted == 1) Signals.committed(BANK_ACCEPTED,order.id);
            return inserted == 1;
        }));
        // The remote commit has already happened. Lose the first response outside the transaction.
        if (created && order.fault == Fault.TIMEOUT) Thread.sleep(4000);
        return status(order.id);
    }

    @GetMapping("/operations/{id}")
    Map<String,Object> status(@PathVariable UUID id) {
        var rows = db.queryForList("select id,owner,amount,kind,fault,state from operations where id=?",id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    private void settle(UUID id) {
        var rows = db.queryForList("select * from operations where id=? and state='PENDING' and due<=now() for update",id);
        if (rows.isEmpty()) return;
        var op = rows.getFirst();
        long delta = (long) op.get("amount") * ("DEPOSIT".equals(op.get("kind")) ? -1 : 1);
        boolean accepted = !"DECLINE".equals(op.get("fault")) &&
                db.update("update accounts set balance=balance+? where owner=? and balance+?>=0",
                        delta,op.get("owner"),delta) == 1;
        db.update("update operations set state=? where id=?",accepted ? "SUCCESS" : "FAILED",id);
    }

    @Scheduled(fixedDelay=1000)
    void notifyWallet() {
        for (var row : db.queryForList("select id,correlation_id from operations where not notified and due<=now() order by due limit 20")) {
            UUID id=(UUID)row.get("id");
            try (var scope=new Correlation(java.util.Objects.toString(row.get("correlation_id"),null),id)) {
                tx.executeWithoutResult(s -> settle(id));
                var fault = status(id).get("fault");
                try {
                    // TIMEOUT deliberately drops the callback too, exercising status reconciliation.
                    if (!"TIMEOUT".equals(fault)) {
                        for (int i=0; i<("DUPLICATE".equals(fault) ? 2 : 1); i++)
                            callbacks.post().uri("/internal/bank-events/{id}",id).retrieve().toBodilessEntity();
                    }
                    db.update("update operations set notified=true where id=?",id);
                } catch (RestClientException unavailable) {
                    Signals.emit(CALLBACK_RETRY,unavailable);
                    db.update("update operations set due=now()+interval '10 seconds' where id=?",id);
                }
            }
        }
    }
}
