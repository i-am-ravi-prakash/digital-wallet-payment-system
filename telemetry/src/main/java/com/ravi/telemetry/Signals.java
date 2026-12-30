package com.ravi.telemetry;

import com.ravi.telemetry.SafeJson.Event;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.*;
import java.util.UUID;

public final class Signals {
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger("wallet.events");
    private Signals() {}

    public static <E extends RuntimeException> E rejection(SafeJson.Reason reason,E error) {
        org.slf4j.MDC.put("reason",reason.name());
        return error;
    }

    public static void committed(Event event, UUID payment) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try (var scope=new Correlation(Correlation.current().toString(),payment)) {
                    emit(event,null);
                }
            }
        });
    }
    public static void emit(Event event, Throwable error) {
        io.micrometer.core.instrument.Metrics.counter("payment.events","event",event.name()).increment();
        if (error!=null) LOG.warn(event.name(),error);
        else LOG.info(event.name());
    }
}
