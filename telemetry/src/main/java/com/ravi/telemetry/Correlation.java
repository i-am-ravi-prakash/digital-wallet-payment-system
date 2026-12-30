package com.ravi.telemetry;

import java.util.*;
import org.slf4j.MDC;

public final class Correlation implements AutoCloseable {
    public static final String HEADER="X-Correlation-ID";
    private final Map<String,String> previous=MDC.getCopyOfContextMap();

    static boolean valid(String id) {
        return id!=null && id.matches("(?i)[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}");
    }
    public static UUID current() {
        var raw=MDC.get("correlationId");
        return valid(raw) ? UUID.fromString(raw) : UUID.randomUUID();
    }
    public Correlation(String raw, UUID payment) {
        UUID id=valid(raw) ? UUID.fromString(raw) : payment==null ? UUID.randomUUID() : payment;
        MDC.put("correlationId",id.toString());
        if (payment!=null) MDC.put("paymentId",payment.toString());
        else MDC.remove("paymentId");
    }
    @Override public void close() {
        if (previous==null) MDC.clear();
        else MDC.setContextMap(previous);
    }
}
