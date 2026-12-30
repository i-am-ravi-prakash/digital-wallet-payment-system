package com.ravi.telemetry;

import java.io.IOException;
import org.slf4j.MDC;
import com.ravi.telemetry.SafeJson.Reason;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;
import static com.ravi.telemetry.SafeJson.Event.*;

public final class RequestContext extends OncePerRequestFilter {
    public RequestContext(io.micrometer.core.instrument.MeterRegistry registry) {
        for (var event : SafeJson.Event.values()) registry.counter("payment.events","event",event.name());
    }

    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,
            FilterChain chain) throws ServletException,IOException {
        try (var scope=new Correlation(request.getHeader(Correlation.HEADER),null)) {
            // Correlation spans the journey. Request IDs identify individual HTTP attempts.
            MDC.put("requestId",java.util.UUID.randomUUID().toString());
            response.setHeader("X-Request-ID",MDC.get("requestId"));
            response.setHeader(Correlation.HEADER,Correlation.current().toString());
            try { chain.doFilter(request,response); }
            catch (ServletException | IOException | RuntimeException error) {
                Signals.emit(HTTP_ERROR,error);
                throw error;
            }
            if (!request.getRequestURI().startsWith("/actuator/")) {
                int status=response.getStatus();
                MDC.put("httpStatus",Integer.toString(status));
                if (status>=400 && status<500 && MDC.get("reason")==null) {
                    Reason reason=switch(status) {
                        case 400 -> Reason.INVALID_INPUT;
                        case 401 -> Reason.UNAUTHORIZED;
                        case 403 -> Reason.FORBIDDEN;
                        case 404 -> Reason.NOT_FOUND;
                        case 409 -> Reason.CONFLICT;
                        case 423 -> Reason.PIN_LOCKED;
                        case 429 -> Reason.RATE_LIMITED;
                        default -> Reason.OTHER;
                    };
                    MDC.put("reason",reason.name());
                }
                Signals.emit(response.getStatus()>=500 ? HTTP_ERROR :
                        response.getStatus()>=400 ? HTTP_REJECTED : HTTP_OK,null);
            }
        }
    }
}
