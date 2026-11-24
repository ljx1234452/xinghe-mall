package com.commerceai.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LoginLimitFilterTest {
    private static final String PATH = "/api/customer/login";
    private static final String IP = "192.0.2.8";
    private final RedisLoginAttempts attempts = mock(RedisLoginAttempts.class);
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final FilterChain chain = mock(FilterChain.class);

    LoginLimitFilterTest() {
        beans.addBean("attempts", attempts);
    }

    @Test
    void blocksBeforeAuthenticationAndReturnsTheRemainingTime() throws Exception {
        var request = login();
        request.addHeader("X-Forwarded-For", "192.0.2.99");
        when(attempts.reserve("customer", "buyer", IP)).thenReturn(new RedisLoginAttempts.Attempt("key", null, 42));

        filter().doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("42");
        assertThat(response.getContentAsString()).contains("登录尝试过多，请在 42 秒后重试");
        verifyNoInteractions(chain);
    }

    @Test
    void onlyClearsTheReservedWindowAfterSuccessfulAuthentication() throws Exception {
        var request = login();
        var allowed = new RedisLoginAttempts.Attempt("key", "window", 0);
        when(attempts.reserve("customer", "buyer", IP)).thenReturn(allowed);
        var filter = filter();
        var success = mock(AuthenticationSuccessHandler.class);

        filter.doFilter(request, response, chain);
        verify(chain).doFilter(request, response);
        verify(attempts, never()).clear(allowed);

        filter.clearOnSuccess(success).onAuthenticationSuccess(request, response, null);
        verify(attempts).clear(allowed);
        verify(success).onAuthenticationSuccess(request, response, null);
    }

    @Test
    void ignoresBrowsingAndRejectsLoginTemporarilyIfRedisFails() throws Exception {
        var browsing = new MockHttpServletRequest("GET", "/api/customer/orders");
        filter().doFilter(browsing, response, chain);
        verify(chain).doFilter(browsing, response);
        verifyNoInteractions(attempts);

        when(attempts.reserve("customer", "buyer", IP)).thenThrow(new RedisConnectionFailureException("unavailable"));
        var failed = new MockHttpServletResponse();
        var authentication = mock(FilterChain.class);
        filter().doFilter(login(), failed, authentication);
        assertThat(failed.getStatus()).isEqualTo(503);
        verifyNoInteractions(authentication);
    }

    private LoginLimitFilter filter() {
        return new LoginLimitFilter(beans.getBeanProvider(RedisLoginAttempts.class), PATH, "customer");
    }

    private static MockHttpServletRequest login() {
        var request = new MockHttpServletRequest("POST", PATH);
        request.setRemoteAddr(IP);
        request.setParameter("username", "buyer");
        return request;
    }
}
