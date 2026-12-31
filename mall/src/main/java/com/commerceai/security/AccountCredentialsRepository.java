package com.commerceai.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * 平台账号（管理员与商家）凭据及访问控制状态仓储。
 * 关联查询 {@code platform_account} 与 {@code platform_shop}，同时承载密码哈希加载、
 * 实时会话版本校验与商家并发安全的乐观锁改密操作。
 */
@Repository
public class AccountCredentialsRepository {
    private static final String ACCESS_COLUMNS = """
            a.username, a.shop_id, a.role, a.enabled, a.must_change_password, a.session_version,
            s.name AS shop_name, s.enabled AS shop_enabled, s.access_version AS shop_access_version,
            s.approval_status AS shop_approval_status, s.review_reason AS shop_review_reason
            """;
    private static final String ACCOUNT_BY_USERNAME = """
            FROM platform_account a
            LEFT JOIN platform_shop s ON s.id = a.shop_id
            WHERE a.username = ?
            """;

    private final JdbcTemplate jdbc;

    public AccountCredentialsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 查询账号及其关联店铺的实时启用状态与版本号（不含密码哈希，供每次请求鉴权复核）。 */
    public Optional<Access> findAccess(String username) {
        return jdbc.query("SELECT " + ACCESS_COLUMNS + ACCOUNT_BY_USERNAME,
                (row, index) -> readAccess(row), username).stream().findFirst();
    }

    /** 加载登录认证或改密校验所需的完整凭据（含密码哈希与访问快照）。 */
    Optional<Credentials> findCredentials(String username) {
        return jdbc.query("SELECT a.password_hash, " + ACCESS_COLUMNS + ACCOUNT_BY_USERNAME,
                (row, index) -> new Credentials(readAccess(row), row.getString("password_hash")), username)
                .stream().findFirst();
    }

    /**
     * 商家修改密码：按未开店（{@code shop_id IS NULL}）与已绑店拆分为两条 CAS 更新 SQL，
     * 避免无店商家因 {@code shop_id = NULL} 或 {@code INNER JOIN} 失败被误踢 401；
     * 成功后清除强制改密标记并自增 {@code session_version}，使该账号所有既有会话立即失效。
     */
    boolean replacePassword(MerchantIdentity merchant, String passwordHash) {
        if (merchant.tenantId() == null) {
            return jdbc.update("""
                    UPDATE platform_account
                    SET password_hash = ?, must_change_password = FALSE, session_version = session_version + 1
                    WHERE username = ? AND role = 'MERCHANT' AND enabled = TRUE
                        AND must_change_password = ? AND session_version = ? AND shop_id IS NULL
                    """, passwordHash, merchant.username(), merchant.mustChangePassword(),
                    merchant.sessionVersion()) == 1;
        }
        return jdbc.update("""
                UPDATE platform_account a
                JOIN platform_shop s ON s.id = a.shop_id
                SET a.password_hash = ?, a.must_change_password = FALSE, a.session_version = a.session_version + 1
                WHERE a.username = ? AND a.shop_id = ? AND a.role = 'MERCHANT'
                    AND a.enabled = TRUE AND a.must_change_password = ? AND a.session_version = ?
                    AND s.access_version = ? AND (s.approval_status IN ('pending', 'rejected') OR s.enabled = TRUE)
                """, passwordHash, merchant.username(), merchant.tenantId(), merchant.mustChangePassword(),
                merchant.sessionVersion(), merchant.shopAccessVersion()) == 1;
    }

    private static Access readAccess(ResultSet row) throws SQLException {
        return new Access(row.getString("username"), row.getString("shop_id"), row.getString("shop_name"),
                row.getString("role"), row.getBoolean("enabled"), row.getBoolean("shop_enabled"),
                row.getBoolean("must_change_password"), row.getLong("session_version"), row.getLong("shop_access_version"),
                row.getString("shop_approval_status"), row.getString("shop_review_reason"));
    }

    /**
     * 账号与所属店铺的实时访问控制视图。
     * 拆分登录资格（{@link #canSignIn}）与店铺业务资格（{@link #canAccessShopOperations}）：
     * 未开店、待审核、已驳回商家允许登录访问入驻页，但仅审核通过且营业中的店铺允许访问业务接口。
     */
    public record Access(String username, String shopId, String shopName, String role, boolean enabled,
                         boolean shopEnabled, boolean mustChangePassword, long sessionVersion, long shopAccessVersion,
                         String shopApprovalStatus, String shopReviewReason) {
        public static final String MERCHANT = "MERCHANT";
        public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
        public static final String APPROVED = "approved";
        public static final String PENDING = "pending";
        public static final String REJECTED = "rejected";

        public Access(String username, String shopId, String shopName, String role, boolean enabled,
                      boolean shopEnabled, boolean mustChangePassword, long sessionVersion, long shopAccessVersion) {
            this(username, shopId, shopName, role, enabled, shopEnabled, mustChangePassword, sessionVersion,
                    shopAccessVersion, shopId == null ? null : APPROVED, null);
        }

        public boolean canSignIn() {
            if (!enabled) return false;
            return switch (role) {
                case MERCHANT -> shopId == null
                        || PENDING.equals(shopApprovalStatus)
                        || REJECTED.equals(shopApprovalStatus)
                        || (APPROVED.equals(shopApprovalStatus) && shopEnabled);
                case PLATFORM_ADMIN -> shopId == null;
                default -> false;
            };
        }

        public boolean canAccessShopOperations() {
            return enabled && MERCHANT.equals(role) && shopId != null
                    && APPROVED.equals(shopApprovalStatus) && shopEnabled;
        }

        public String onboardingStatus() {
            if (shopId == null) return "none";
            return shopApprovalStatus == null ? "none" : shopApprovalStatus;
        }
    }

    /** 内部凭据载体，组合访问控制快照与 BCrypt 密码哈希。 */
    record Credentials(Access access, String passwordHash) {}
}
