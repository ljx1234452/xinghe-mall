package com.commerceai.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

final class AccountAccessFilter extends OncePerRequestFilter {
    private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();
    static final RequestMatcher MERCHANT_API = PATHS.matcher("/api/merchant/**");
    static final RequestMatcher PLATFORM_API = PATHS.matcher("/api/platform/**");
    static final RequestMatcher PLATFORM_CSRF = PATHS.matcher(HttpMethod.GET, "/api/platform/csrf");
    private static final RequestMatcher MERCHANT_SESSION = PATHS.matcher(HttpMethod.GET, "/api/merchant/session");
    private static final RequestMatcher CHANGE_PASSWORD = PATHS.matcher(HttpMethod.POST, "/api/merchant/session/password");
    private final AccountCredentialsRepository accounts;
    private final SessionScope scope;

    AccountAccessFilter(AccountCredentialsRepository accounts, SessionScope scope) {
        this.accounts = accounts;
        this.scope = scope;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return scope == SessionScope.PLATFORM ? PLATFORM_CSRF.matches(request) : !MERCHANT_API.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        var access = authentication != null && authentication.getPrincipal() instanceof AccountPrincipal principal
                ? accounts.findAccess(principal.getUsername()).filter(principal::matches).orElse(null)
                : null;
        if (access == null) {
            scope.end(request, response, authentication);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }

        if (scope == SessionScope.MERCHANT) {
            String expectedTenant = request.getHeader("X-Expected-Tenant");
            if (expectedTenant != null && !expectedTenant.equals(access.shopId())) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            if (access.mustChangePassword() && !MERCHANT_SESSION.matches(request) && !CHANGE_PASSWORD.matches(request)) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            MerchantIdentity.bind(request, access);
        }
        chain.doFilter(request, response);
    }
}
