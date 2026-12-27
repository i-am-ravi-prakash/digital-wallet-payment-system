package com.ravi.wallet;

import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.util.backoff.FixedBackOff;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class Events {
    static final String TOPIC="wallet.payment.finalized.v1";
    private final JdbcTemplate db;
    private final KafkaTemplate<String,String> kafka;
    Events(JdbcTemplate db,KafkaTemplate<String,String> kafka) { this.db=db; this.kafka=kafka; }

    @Bean
    DefaultErrorHandler receiptErrors() {
        var recoverer = new DeadLetterPublishingRecoverer(kafka);
        recoverer.setFailIfSendResultIsError(true);
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));
    }

    @Scheduled(fixedDelay=750)
    void publish() {
        for(UUID id:db.queryForList("select id from outbox where not sent order by created limit 50",UUID.class)) {
            try {
                kafka.send(TOPIC,id.toString(),id.toString()).get(12,TimeUnit.SECONDS);
                db.update("update outbox set sent=true where id=?",id);
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch(Exception unavailable) {
                org.slf4j.LoggerFactory.getLogger(Events.class).warn("Will retry outbox event {}",id);
                return;
            }
        }
    }

    @KafkaListener(topics=TOPIC,groupId="wallet-receipts-v1")
    void receive(String id) {
        db.update("insert into inbox(id) select id from outbox where id=? on conflict do nothing",UUID.fromString(id));
    }
}
