package com.ravi.telemetry;

import ch.qos.logback.classic.*;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.slf4j.*;
import org.springframework.mock.web.*;
import static org.junit.jupiter.api.Assertions.*;

class SafeJsonTest {
    @Test void dropsUnknownFieldsAndExceptionMessages() throws Exception {
        String secret="mpin=123456 transactionPin=654321 Bearer hidden 9876543210 123456789012345 a@b.in";
        var logger=(ch.qos.logback.classic.Logger)LoggerFactory.getLogger("wallet.events");
        var event=new LoggingEvent("test",logger,Level.WARN,secret,new RuntimeException(secret),null);
        event.setMDCPropertyMap(Map.of("paymentId",secret,"token",secret));
        String json=new SafeJson().format(event);
        var row=new ObjectMapper().readTree(json);
        assertTrue(row.path("message").asText().startsWith("REDACTED java.lang.RuntimeException"));
        for (String value:secret.split(" ")) assertFalse(json.contains(value));
    }
    @Test void restoresContextOnFailureAndReplacesUntrustedHeader() {
        var request=new MockHttpServletRequest("GET","/wallet");
        request.addHeader(Correlation.HEADER,"bad\nmpin=000000");
        var response=new MockHttpServletResponse();
        UUID outer=UUID.randomUUID();
        try (var scope=new Correlation(null,outer)) {
            assertThrows(IllegalStateException.class,()->new RequestContext(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()).doFilter(request,response,(a,b)->{
                assertNull(MDC.get("paymentId"));
                assertEquals(Correlation.current().toString(),response.getHeader(Correlation.HEADER));
                throw new IllegalStateException();
            }));
            assertEquals(outer,Correlation.current());
        }
        assertNull(MDC.get("correlationId"));
    }
    @Test void propagatesValidId() throws Exception {
        UUID id=UUID.randomUUID();
        var request=new MockHttpServletRequest("POST","/api/v1/auth/login");
        request.addHeader(Correlation.HEADER,id.toString());
        new RequestContext(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()).doFilter(request,new MockHttpServletResponse(),(a,b)->assertEquals(id,Correlation.current()));
        assertNull(MDC.get("correlationId"));
    }
}
