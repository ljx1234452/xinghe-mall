package com.commerceai;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TraceIdFilterTest {
    private final TraceIdFilter filter = new TraceIdFilter();

    @ParameterizedTest
    @ValueSource(strings = {"Z", "External_Trace-123", "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_-"})
    void echoesValidIdsAndScopesMdcToTheRequest(String traceId) throws Exception {
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        request.addHeader(TraceIdFilter.HEADER_NAME, traceId);

        filter.doFilter(request, response, (ignoredRequest, ignoredResponse) -> {
            assertThat(response.getHeader(TraceIdFilter.HEADER_NAME)).isEqualTo(traceId);
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isEqualTo(traceId);
        });

        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"bad id", "trace\r\nnewline", "订单", "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_--"})
    void replacesMissingOrInvalidIds(String traceId) throws Exception {
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        if (traceId != null) request.addHeader(TraceIdFilter.HEADER_NAME, traceId);

        filter.doFilter(request, response, (ignoredRequest, ignoredResponse) -> {
            String generated = response.getHeader(TraceIdFilter.HEADER_NAME);
            assertThat(UUID.fromString(generated).toString()).isEqualTo(generated);
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isEqualTo(generated);
        });

        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void clearsMdcWhenTheFilterChainThrows() {
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        request.addHeader(TraceIdFilter.HEADER_NAME, "trace-on-error");

        assertThatThrownBy(() -> filter.doFilter(request, response, (ignoredRequest, ignoredResponse) -> {
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isEqualTo("trace-on-error");
            throw new ServletException("test failure");
        })).isInstanceOf(ServletException.class);

        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }
}
