package com.commerceai.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 登录入口限流前置过滤器（置于 {@code UsernamePasswordAuthenticationFilter} 之前）。
 * <p>
 * 仅拦截对应端点的 POST 登录请求：
 * - 直接采用 Servlet 容器提供的直连对端地址 {@code getRemoteAddr()}，不信任客户端伪造的转发头；
 * - 若触发限流则返回 429 及 {@code Retry-After} 响应头；若 Redis 故障则快速失败返回 503（fail-closed）；
 * - 通过 {@link #clearOnSuccess} 包装登录成功处理器，在密码校验通过后清理当前限流窗口计数。
 */
final class LoginLimitFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(LoginLimitFilter.class);
    private static final String ATTEMPT = LoginLimitFilter.class.getName() + ".attempt";
    private final ObjectProvider<RedisLoginAttempts> attempts;
    private final PathPatternRequestMatcher login;
    private final String entrance;

    LoginLimitFilter(ObjectProvider<RedisLoginAttempts> attempts, String path, String entrance) {
        this.attempts = attempts;
        this.login = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, path);
        this.entrance = entrance;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !login.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var limiter = attempts.getIfAvailable();
        if (limiter != null) {
            RedisLoginAttempts.Attempt attempt;
            try {
                // The direct peer comes from the servlet container, without trusting client-supplied forwarding headers.
                attempt = limiter.reserve(entrance, request.getParameter("username"), request.getRemoteAddr());
            } catch (DataAccessException error) {
                log.warn("Redis login limit unavailable for {}", entrance, error);
                problem(response, HttpStatus.SERVICE_UNAVAILABLE, "登录服务暂时不可用，请稍后重试。");
                return;
            }
            if (attempt.retryAfterSeconds() > 0) {
                response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(attempt.retryAfterSeconds()));
                problem(response, HttpStatus.TOO_MANY_REQUESTS,
                        "登录尝试过多，请在 " + attempt.retryAfterSeconds() + " 秒后重试");
                return;
            }
            request.setAttribute(ATTEMPT, attempt);
        }
        chain.doFilter(request, response);
    }

    AuthenticationSuccessHandler clearOnSuccess(AuthenticationSuccessHandler success) {
        return (request, response, authentication) -> {
            if (request.getAttribute(ATTEMPT) instanceof RedisLoginAttempts.Attempt attempt) {
                try {
                    attempts.getObject().clear(attempt);
                } catch (DataAccessException error) {
                    log.warn("Redis login counter could not be cleared for {}", entrance, error);
                }
            }
            success.onAuthenticationSuccess(request, response, authentication);
        };
    }

    private static void problem(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("""
                {"status":%d,"detail":"%s"}
                """.formatted(status.value(), detail));
    }
}
