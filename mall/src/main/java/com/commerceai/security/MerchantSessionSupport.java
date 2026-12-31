package com.commerceai.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 商家会话主体无损刷新助手。
 * <p>
 * 用于未开店商家提交开店申请（在事务提交返回后由 Controller 调用）以及多标签懒刷新场景：
 * 以最新数据库访问状态重建 {@link AccountPrincipal}，立即擦除凭据并持久化回 {@link SessionScope#MERCHANT}，
 * 避免会话内残留密码哈希或因 {@code shopId} 演进误踢 401。
 */
public final class MerchantSessionSupport {
    private MerchantSessionSupport() {}

    public static void refreshPrincipal(HttpServletRequest request, HttpServletResponse response,
                                        AccountCredentialsRepository.Access access) {
        AccountPrincipal rebuilt = new AccountPrincipal(access, "");
        rebuilt.eraseCredentials();
        Authentication current = SecurityContextHolder.getContext().getAuthentication();
        var updated = UsernamePasswordAuthenticationToken.authenticated(rebuilt, null, rebuilt.getAuthorities());
        if (current != null) {
            updated.setDetails(current.getDetails());
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(updated);
        SecurityContextHolder.setContext(context);
        SessionScope.MERCHANT.context().saveContext(context, request, response);
        MerchantIdentity.bind(request, access);
    }
}
