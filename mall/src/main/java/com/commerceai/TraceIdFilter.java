package com.commerceai;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class TraceIdFilter extends OncePerRequestFilter {
    public static final String HEADER_NAME = "X-Request-Id";
    public static final String MDC_KEY = "traceId";
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Logger LOG = LoggerFactory.getLogger(TraceIdFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = request.getHeader(HEADER_NAME);
        if (traceId == null || !VALID_ID.matcher(traceId).matches()) {
            traceId = UUID.randomUUID().toString();
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        MDC.put(MDC_KEY, traceId);
        try {
            response.setHeader(HEADER_NAME, traceId);
            if (path.equals("/api/customer/assistant/send") || path.equals("/api/customer/assistant/send/stream")) {
                LOG.info("Mall assistant ingress {} {}", request.getMethod(), path);
            }
            chain.doFilter(request, response);
        } finally {
            if (path.startsWith("/internal/mall-tools/")) {
                Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                LOG.info("Mall tools callback {} {} status={}", request.getMethod(),
                        route == null ? "/internal/mall-tools/**" : route, response.getStatus());
            }
            MDC.remove(MDC_KEY);
        }
    }
}
