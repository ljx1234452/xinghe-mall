package com.commerceai.security;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.io.Serial;
import java.util.List;
import java.util.Objects;

final class AccountPrincipal extends User {
    @Serial
    private static final long serialVersionUID = 1L;

    private final String role;
    private final String shopId;
    private final long sessionVersion;
    private final long shopAccessVersion;

    AccountPrincipal(AccountCredentialsRepository.Access access, String passwordHash) {
        super(access.username(), passwordHash, access.canSignIn(), true, true, true,
                List.of(new SimpleGrantedAuthority("ROLE_" + access.role())));
        this.role = access.role();
        this.shopId = access.shopId();
        this.sessionVersion = access.sessionVersion();
        this.shopAccessVersion = access.shopAccessVersion();
    }

    boolean matches(AccountCredentialsRepository.Access access) {
        return access.canSignIn() && role.equals(access.role()) && Objects.equals(shopId, access.shopId())
                && sessionVersion == access.sessionVersion() && shopAccessVersion == access.shopAccessVersion();
    }
}
