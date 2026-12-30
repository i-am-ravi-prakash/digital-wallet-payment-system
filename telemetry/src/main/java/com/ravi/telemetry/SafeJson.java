package com.ravi.telemetry;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.logging.structured.StructuredLogFormatter;

/** Only fixed application events may supply message text. Framework messages can
 * contain SQL arguments, request bodies, Kafka payloads or credentials. */
public final class SafeJson implements StructuredLogFormatter<ILoggingEvent> {
    private static final ObjectMapper JSON = new ObjectMapper();
    public enum Event {
        HTTP_OK, HTTP_REJECTED, HTTP_ERROR, PAYMENT_SUBMITTED, PAYMENT_SUCCESS, PAYMENT_FAILED,
        REQUEST_CREATED, REQUEST_DECIDED, BANK_ACCEPTED, BANK_RETRY, CALLBACK_RETRY,
        OUTBOX_SENT, OUTBOX_RETRY, RECEIPT_SAVED
    }

    @Override public String format(ILoggingEvent e) {
        var row = new LinkedHashMap<String,Object>();
        row.put("timestamp", e.getInstant().toString());
        row.put("service", System.getenv().getOrDefault("TELEMETRY_SERVICE","wallet"));
        row.put("environment", System.getenv().getOrDefault("TELEMETRY_ENV","local"));
        row.put("level", e.getLevel().toString());
        var message = "FRAMEWORK_EVENT";
        if ("wallet.events".equals(e.getLoggerName()) && e.getMessage()!=null) {
            try { message = Event.valueOf(e.getMessage()).name(); }
            catch (IllegalArgumentException ignored) { message = "REDACTED"; }
        }
        var mdc = e.getMDCPropertyMap();
        for (String key : List.of("correlationId","paymentId")) {
            String value = mdc.get(key);
            if (value!=null && Correlation.valid(value)) row.put(key,value);
        }
        if (e.getThrowableProxy()!=null) {
            var cause = e.getThrowableProxy();
            for (int i=0; i<8 && cause.getCause()!=null; i++) cause=cause.getCause();
            String type = cause.getClassName();
            if (type.matches("[A-Za-z0-9_.$]{1,160}")) message += " " + type;
            for (var proxy : e.getThrowableProxy().getStackTraceElementProxyArray()) {
                var frame=proxy.getStackTraceElement();
                if (frame.getClassName().startsWith("com.ravi.") && frame.getLineNumber()>0) {
                    message += " at " + frame;
                    break;
                }
            }
        }
        row.put("message",message);
        try { return JSON.writeValueAsString(row)+"\n"; }
        catch (java.io.IOException failure) { return "{\"message\":\"ENCODING_ERROR\"}\n"; }
    }
}
