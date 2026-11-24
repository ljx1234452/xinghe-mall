package com.commerceai.security;

import com.commerceai.order.CustomerAccounts;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

final class CustomerAccessFilter extends OncePerRequestFilter {
    private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();
    static final PathPatternRequestMatcher CSRF = PATHS.matcher(HttpMethod.GET, "/api/customer/csrf");
    static final PathPatternRequestMatcher REGISTER = PATHS.matcher(HttpMethod.POST, "/api/customer/register");
    private final ObjectProvider<CustomerAccounts> accounts;

    CustomerAccessFilter(ObjectProvider<CustomerAccounts> accounts) {
        this.accounts = accounts;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return CSRF.matches(request) || REGISTER.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var repository = accounts.getIfAvailable();
        if (authentication == null || repository == null || !repository.sessionActive(authentication.getPrincipal())) {
            SessionScope.CUSTOMER.end(request, response, authentication);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }
}
