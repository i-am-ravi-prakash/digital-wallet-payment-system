package com.ravi.telemetry;

import java.io.IOException;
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
            response.setHeader(Correlation.HEADER,Correlation.current().toString());
            try { chain.doFilter(request,response); }
            catch (ServletException | IOException | RuntimeException error) {
                Signals.emit(HTTP_ERROR,error);
                throw error;
            }
            if (!request.getRequestURI().startsWith("/actuator/")) {
                Signals.emit(response.getStatus()>=500 ? HTTP_ERROR :
                        response.getStatus()>=400 ? HTTP_REJECTED : HTTP_OK,null);
            }
        }
    }
}
