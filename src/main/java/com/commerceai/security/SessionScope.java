package com.commerceai.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

enum SessionScope {
    PLATFORM("XINGHE_PLATFORM_SECURITY_CONTEXT", "XINGHE_PLATFORM_CSRF_TOKEN"),
    CUSTOMER("XINGHE_CUSTOMER_SECURITY_CONTEXT", "XINGHE_CUSTOMER_CSRF_TOKEN"),
    MERCHANT(null, null);

    private final HttpSessionSecurityContextRepository context = new HttpSessionSecurityContextRepository();
    private final HttpSessionCsrfTokenRepository csrf = new HttpSessionCsrfTokenRepository();
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();
    private final CsrfLogoutHandler csrfLogout = new CsrfLogoutHandler(csrf);

    SessionScope(String contextKey, String csrfKey) {
        if (contextKey != null) {
            context.setSpringSecurityContextKey(contextKey);
            csrf.setSessionAttributeName(csrfKey);
        }
        // The other scope can still be signed in on the same browser session.
        logout.setInvalidateHttpSession(false);
        logout.setSecurityContextRepository(context);
    }

    HttpSessionSecurityContextRepository context() {
        return context;
    }

    HttpSessionCsrfTokenRepository csrf() {
        return csrf;
    }

    void end(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        logout.logout(request, response, authentication);
        csrfLogout.logout(request, response, authentication);
    }
}
