package com.commerceai.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.session.Session;

/**
 * 多端会话与 CSRF 隔离作用域枚举。
 * <p>
 * 平台治理端（PLATFORM）、顾客端（CUSTOMER）与商家端（MERCHANT）共享同一个底层 HttpSession，
 * 但各自使用独立的 Session 属性键保存 {@link SecurityContext} 与 CSRF Token；
 * 退出或踢下线时仅清理当前作用域的上下文与 CSRF，不销毁整个 HttpSession（{@code invalidateHttpSession(false)}），
 * 从而支持同一浏览器中 A/B/C 三端同时保持独立登录态且互不干扰。
 */
enum SessionScope {
    PLATFORM("XINGHE_PLATFORM_SECURITY_CONTEXT", "XINGHE_PLATFORM_CSRF_TOKEN"),
    CUSTOMER("XINGHE_CUSTOMER_SECURITY_CONTEXT", "XINGHE_CUSTOMER_CSRF_TOKEN"),
    /** 商家端复用 Spring Security 默认属性键，与历史会话结构兼容。 */
    MERCHANT(null, null);

    private final HttpSessionSecurityContextRepository context = new HttpSessionSecurityContextRepository();
    private final HttpSessionCsrfTokenRepository csrf = new HttpSessionCsrfTokenRepository();
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();
    private final CsrfLogoutHandler csrfLogout = new CsrfLogoutHandler(csrf);
    private final String contextKey;

    SessionScope(String contextKey, String csrfKey) {
        this.contextKey = contextKey == null
                ? HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY : contextKey;
        if (contextKey != null) {
            context.setSpringSecurityContextKey(contextKey);
            csrf.setSessionAttributeName(csrfKey);
        }
        // 仅移除当前端的安全上下文，避免退出一端时连带登出同浏览器的其他端会话。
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

    /** 从底层 Spring Session 快照中按作用域键读取认证信息（供 SSE 长连接实时复核使用）。 */
    Authentication authentication(Session session) {
        Object stored = session.getAttribute(contextKey);
        return stored instanceof SecurityContext security ? security.getAuthentication() : null;
    }

    /** 清理当前作用域下的认证态与对应的 CSRF Token。 */
    void end(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        logout.logout(request, response, authentication);
        csrfLogout.logout(request, response, authentication);
    }
}
