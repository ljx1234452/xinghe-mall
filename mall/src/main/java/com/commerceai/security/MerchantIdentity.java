package com.commerceai.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;

/**
 * 当前请求已通过鉴权复核的商家租户身份上下文。
 * 由 {@link AccountAccessFilter} 在每次商家 API 请求进入业务层前绑定至 {@link HttpServletRequest} 属性，
 * 确保业务层始终以服务端核实的 {@code tenantId}（即 {@code shopId}，未开店时为 {@code null}）作为多租户隔离边界。
 */
public record MerchantIdentity(String username, String tenantId, String shopName, boolean mustChangePassword,
                               long sessionVersion, long shopAccessVersion,
                               String approvalStatus, boolean shopReady, String reviewReason) {
    private static final String ATTRIBUTE = MerchantIdentity.class.getName();

    /** 兼容存量测试的 6 参构造器：有店铺 ID 时默认视为已审核通过且营业中。 */
    public MerchantIdentity(String username, String tenantId, String shopName, boolean mustChangePassword,
                            long sessionVersion, long shopAccessVersion) {
        this(username, tenantId, shopName, mustChangePassword, sessionVersion, shopAccessVersion,
                tenantId == null ? "none" : AccountCredentialsRepository.Access.APPROVED,
                tenantId != null, null);
    }

    static void bind(HttpServletRequest request, AccountCredentialsRepository.Access access) {
        request.setAttribute(ATTRIBUTE, new MerchantIdentity(access.username(), access.shopId(), access.shopName(),
                access.mustChangePassword(), access.sessionVersion(), access.shopAccessVersion(),
                access.onboardingStatus(), access.canAccessShopOperations(), access.shopReviewReason()));
    }

    /** 从当前请求提取已绑定的商家租户身份，未登录或未经过商家过滤器时直接抛出 401。 */
    public static MerchantIdentity require(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof MerchantIdentity identity) return identity;
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    /** 复核数据库最新访问状态与请求绑定时的商家身份及版本号快照是否一致。 */
    boolean matches(AccountCredentialsRepository.Access access) {
        return access.canSignIn() && AccountCredentialsRepository.Access.MERCHANT.equals(access.role())
                && username.equals(access.username()) && Objects.equals(tenantId, access.shopId())
                && sessionVersion == access.sessionVersion() && shopAccessVersion == access.shopAccessVersion()
                && mustChangePassword == access.mustChangePassword();
    }
}
