package com.commerceai.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public record MerchantIdentity(String username, String tenantId, String shopName, boolean mustChangePassword,
                               long sessionVersion, long shopAccessVersion) {
    private static final String ATTRIBUTE = MerchantIdentity.class.getName();

    static void bind(HttpServletRequest request, AccountCredentialsRepository.Access access) {
        request.setAttribute(ATTRIBUTE, new MerchantIdentity(access.username(), access.shopId(), access.shopName(),
                access.mustChangePassword(), access.sessionVersion(), access.shopAccessVersion()));
    }

    public static MerchantIdentity require(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof MerchantIdentity identity) return identity;
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    boolean matches(AccountCredentialsRepository.Access access) {
        return access.canSignIn() && AccountCredentialsRepository.Access.MERCHANT.equals(access.role())
                && username.equals(access.username()) && tenantId.equals(access.shopId())
                && sessionVersion == access.sessionVersion() && shopAccessVersion == access.shopAccessVersion()
                && mustChangePassword == access.mustChangePassword();
    }
}
