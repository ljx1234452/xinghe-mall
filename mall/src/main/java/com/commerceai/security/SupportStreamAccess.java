package com.commerceai.security;

import com.commerceai.order.CustomerAccounts;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * 客服实时流（SSE 长连接）存续期间的动态会话复核器（仅在 {@code redis-session} Profile 下启用）。
 * <p>
 * 由于 SSE 连接建立后可能持续较长时间，不能仅凭握手时刻的一次性鉴权放行后续推送；
 * 本组件基于 {@link SessionRepository} 每次按会话 ID 重新加载 Redis 会话与数据库实时状态（含版本号与强制改密标记），
 * 一旦顾客或商家在长连接期间登出、改密、被封禁或所属店铺被停用，立即中断事件流推送。
 */
@Component
@Profile("redis-session")
public class SupportStreamAccess {
    private final SessionRepository<?> sessions;
    private final CustomerAccounts customers;
    private final AccountCredentialsRepository merchants;

    public SupportStreamAccess(SessionRepository<?> sessions, CustomerAccounts customers,
                               AccountCredentialsRepository merchants) {
        this.sessions = sessions;
        this.customers = customers;
        this.merchants = merchants;
    }

    public BooleanSupplier customer(HttpServletRequest request, String customer) {
        return verify(request, SessionScope.CUSTOMER, auth ->
                customer.equals(auth.getName()) && customers.sessionActive(auth.getPrincipal()));
    }

    public BooleanSupplier merchant(HttpServletRequest request, MerchantIdentity merchant) {
        return verify(request, SessionScope.MERCHANT, auth ->
                auth.getPrincipal() instanceof AccountPrincipal principal
                        && merchant.username().equals(principal.getUsername())
                        && merchants.findAccess(merchant.username())
                        .filter(principal::matches).filter(merchant::matches)
                        .filter(AccountCredentialsRepository.Access::canAccessShopOperations)
                        .filter(access -> !access.mustChangePassword()).isPresent());
    }

    private BooleanSupplier verify(HttpServletRequest request, SessionScope scope, Predicate<Authentication> access) {
        var session = request.getSession(false);
        if (session == null) return () -> false;
        String id = session.getId();
        return () -> {
            var current = sessions.findById(id);
            if (current == null) return false;
            var auth = scope.authentication(current);
            return auth != null && auth.isAuthenticated() && access.test(auth);
        };
    }
}
