package com.ravi.wallet;

import com.ravi.telemetry.*;
import static com.ravi.telemetry.SafeJson.Event.*;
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
        for(var row:db.queryForList("""
                select o.id,p.correlation_id from outbox o left join payments p on o.id=p.id
                where not o.sent order by o.created limit 50
                """)) {
            UUID id=(UUID)row.get("id");
            try (var scope=new Correlation(java.util.Objects.toString(row.get("correlation_id"),null),id)) {
                try {
                    var record=new org.apache.kafka.clients.producer.ProducerRecord<>(TOPIC,id.toString(),id.toString());
                    record.headers().add(Correlation.HEADER,Correlation.current().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    kafka.send(record).get(12,TimeUnit.SECONDS);
                    db.update("update outbox set sent=true where id=?",id);
                    Signals.emit(OUTBOX_SENT,null);
                } catch(InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                } catch(Exception unavailable) {
                    Signals.emit(OUTBOX_RETRY,unavailable);
                    return;
                }
            }
        }
    }

    @KafkaListener(topics=TOPIC,groupId="wallet-receipts-v1")
    void receive(String id, @org.springframework.messaging.handler.annotation.Header(
            name=Correlation.HEADER, required=false) byte[] header) {
        UUID payment=UUID.fromString(id);
        String raw=header==null ? null : new String(header,java.nio.charset.StandardCharsets.US_ASCII);
        try (var scope=new Correlation(raw,payment)) {
            if (db.update("insert into inbox(id) select id from outbox where id=? on conflict do nothing",payment)==1)
                Signals.emit(RECEIPT_SAVED,null);
        }
    }
}
