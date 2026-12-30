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
        RECIPIENT_RESOLVED, CHALLENGE_ISSUED, TRANSACTION_PIN_VERIFIED, APPROVAL_CONSUMED,
        BALANCES_LOCKED, WALLET_DEBITED, WALLET_CREDITED, FUNDS_RESERVED, RESERVATION_RELEASED,
        COMMAND_REPLAYED, OUTBOX_SENT, OUTBOX_RETRY, RECEIPT_SAVED
    }

    public enum Reason {
        INVALID_TRANSACTION_PIN, INVALID_MPIN, PIN_LOCKED, RATE_LIMITED, INVALID_APPROVAL,
        INSUFFICIENT_FUNDS, RECIPIENT_NOT_FOUND, SELF_TRANSFER, IDEMPOTENCY_CONFLICT,
        WALLET_UNAVAILABLE, INVALID_INPUT, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, CONFLICT, OTHER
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
        for (String key : List.of("correlationId","paymentId","requestId")) {
            String value = mdc.get(key);
            if (value!=null && Correlation.valid(value)) row.put(key,value);
        }
        String kind=mdc.get("paymentType");
        if (kind!=null && Set.of("P2P","WITHDRAWAL","DEPOSIT","REQUEST").contains(kind))
            row.put("paymentType",kind);
        String reason=mdc.get("reason");
        if (reason!=null && message.equals("HTTP_REJECTED")) {
            try { row.put("reason",Reason.valueOf(reason).name()); }
            catch (IllegalArgumentException ignored) { /* Never print arbitrary values. */ }
        }
        String status=mdc.get("httpStatus");
        if (status!=null && status.matches("[1-5][0-9]{2}")) row.put("httpStatus",Integer.parseInt(status));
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
