package com.ondemandmonitoring.order.workflow;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class WorkflowCorrelationFilter extends OncePerRequestFilter {
    static final String HEADER = "X-Correlation-ID";
    private static final String KEY = "orderCorrelationId";

    static UUID current() {
        var value = MDC.get(KEY);
        return value == null ? UUID.randomUUID() : UUID.fromString(value);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        var path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.equals("/api/orders/capabilities")
            && !path.matches("/api/orders/[^/]+/(allowed-actions|workflow-events|pending-revision)")
            && !path.matches("/api/order-(intake|closure|offline|supplements|readiness|surveys|deadlines|progress|offers|files)(/.*)?")
            && !path.matches("/api/order-drafts/[^/]+/(submit-v3|preflight|receipt)(/.*)?");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String id = request.getHeader(HEADER);
        if (id == null || !id.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            id = UUID.randomUUID().toString();
        response.setHeader(HEADER,id);
        response.setHeader("Cache-Control","no-store");
        String previous = MDC.get(KEY);
        try {
            MDC.put(KEY,id);
            chain.doFilter(request,response);
        } finally {
            if (previous == null) MDC.remove(KEY);
            else MDC.put(KEY,previous);
        }
    }
}
