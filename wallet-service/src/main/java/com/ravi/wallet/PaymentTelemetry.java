package com.ravi.wallet;

import com.ravi.telemetry.Signals;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ravi.telemetry.SafeJson.Event.*;

@Component
final class PaymentTelemetry {
    PaymentTelemetry(MeterRegistry registry) {
        for (var kind : List.of(Api.Kind.P2P,Api.Kind.DEPOSIT,Api.Kind.WITHDRAWAL))
            for (var result : List.of("SUCCESS","FAILED"))
                registry.counter("wallet.payments","type",kind.name(),"outcome",result);
    }

    static void type(Api.Kind kind) { MDC.put("paymentType",kind.name()); }

    // Only a new final payment transition contributes to both outcome counters.
    static void outcome(Api.Kind kind,boolean success,UUID payment) {
        Signals.committed(success?PAYMENT_SUCCESS:PAYMENT_FAILED,payment);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                Metrics.counter("wallet.payments","type",kind.name(),
                        "outcome",success?"SUCCESS":"FAILED").increment();
            }
        });
    }
}
