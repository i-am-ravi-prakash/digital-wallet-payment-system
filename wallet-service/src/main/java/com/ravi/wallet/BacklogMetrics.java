package com.ravi.wallet;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sample indexed queues outside the payment path. Scraping never runs SQL. */
@Component
class BacklogMetrics {
    private final JdbcTemplate db;
    private final AtomicLong pending,unsent;

    BacklogMetrics(JdbcTemplate db,MeterRegistry meters) {
        this.db=db;
        pending=meters.gauge("wallet.bank.pending",new AtomicLong());
        unsent=meters.gauge("wallet.outbox.unsent",new AtomicLong());
    }

    @Scheduled(fixedDelay=10000)
    void refresh() {
        pending.set(db.queryForObject("select count(*) from payments where state='PENDING'",Long.class));
        unsent.set(db.queryForObject("select count(*) from outbox where not sent",Long.class));
    }
}
