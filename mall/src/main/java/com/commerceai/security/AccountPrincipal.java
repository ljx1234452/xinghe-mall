package com.commerceai.security;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.io.Serial;
import java.util.List;
import java.util.Objects;

/**
 * 平台管理员与商家账号在会话中持久化的认证主体快照。
 * 记录登录时刻的 {@code sessionVersion}（账号级会话版本号）与 {@code shopAccessVersion}（店铺级访问版本号），
 * 每次请求由 {@link AccountAccessFilter} 与数据库最新状态比对，实现封禁、停店或改密后的实时会话吊销。
 */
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

    /**
     * 校验数据库实时访问状态与当前会话快照的角色、归属店铺及双版本号是否一致。
     * 额外放行未开店商家首次绑定店铺（{@code shopId == null -> non-null} 且 {@code shopAccessVersion == 0}）的多标签懒刷新演进。
     */
    boolean matches(AccountCredentialsRepository.Access access) {
        if (!access.canSignIn() || !role.equals(access.role()) || sessionVersion != access.sessionVersion()) {
            return false;
        }
        if (Objects.equals(shopId, access.shopId())) {
            return shopAccessVersion == access.shopAccessVersion();
        }
        return AccountCredentialsRepository.Access.MERCHANT.equals(role)
                && shopId == null && access.shopId() != null && access.shopAccessVersion() == 0;
    }

    boolean needsShopRefresh(AccountCredentialsRepository.Access access) {
        return AccountCredentialsRepository.Access.MERCHANT.equals(role)
                && shopId == null && access.shopId() != null;
    }
}
