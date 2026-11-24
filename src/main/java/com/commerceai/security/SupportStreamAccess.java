package com.commerceai.security;

import com.commerceai.order.CustomerAccounts;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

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
