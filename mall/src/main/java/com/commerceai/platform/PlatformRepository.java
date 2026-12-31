package com.commerceai.platform;

import com.commerceai.platform.PlatformService.CustomerAccount;
import com.commerceai.platform.PlatformService.MerchantAccount;
import com.commerceai.platform.PlatformService.PublicShop;
import com.commerceai.platform.PlatformService.Shop;
import com.commerceai.platform.PlatformService.StatusChange;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 平台治理持久化仓储。
 * 基于 {@link JdbcTemplate} 管理店铺（{@code platform_shop}）、平台/商家账号（{@code platform_account}）、
 * 顾客访问控制（{@code customer_account_access}）及治理操作审计日志（{@code platform_audit}）。
 * <p>
 * 关键不变量：
 * - 任何启停店铺、启停账号或重置密码的写操作，均同步递增对应的 {@code access_version} 或 {@code session_version}，
 *   以配合安全过滤器实时吊销目标主体已建立的登录会话；
 * - 审核通过/驳回不递增 {@code access_version}，保障商家刷新即可无缝生效；
 * - {@link #shop(String, boolean)} 在 {@code lock=true} 时仅锁定 {@code platform_shop}，不触碰 {@code platform_account}，
 *   杜绝与改密流程形成 AB-BA 死锁。
 */
@Repository
class PlatformRepository {
    private static final String SHOP_LOCK_COLUMNS = """
            s.id, s.name, s.enabled, s.approval_status, s.review_reason, s.reviewed_by, s.reviewed_at,
            s.created_at, s.last_status_at, s.last_status_operator, s.last_status_reason
            """;
    private static final String SHOP_READ_COLUMNS = SHOP_LOCK_COLUMNS + """
            , (SELECT a.username FROM platform_account a
               WHERE a.role = 'MERCHANT' AND a.shop_id = s.id
               ORDER BY a.username LIMIT 1) AS merchant_username
            """;
    private static final String ACCOUNT_COLUMNS = "a.username, a.shop_id, a.enabled, a.must_change_password";
    private static final String CUSTOMER_SELECT = """
            SELECT c.id, c.username, c.nickname, c.created_at, COALESCE(a.enabled, TRUE) AS enabled
            FROM customer_account c LEFT JOIN customer_account_access a ON a.customer_id = c.id
            """;
    private static final String INSERT_SHOP = "INSERT INTO platform_shop (id, name) VALUES (?, ?)";
    private static final String INSERT_ACCOUNT = """
            INSERT INTO platform_account (username, shop_id, role, password_hash, must_change_password)
            VALUES (?, ?, ?, ?, ?)
            """;

    private static final RowMapper<Shop> SHOP_LOCKED = (row, index) -> readShop(row, false);
    private static final RowMapper<Shop> SHOP_WITH_MERCHANT = (row, index) -> readShop(row, true);
    private static final RowMapper<MerchantAccount> ACCOUNT = (row, index) -> new MerchantAccount(
            row.getString("username"), row.getString("shop_id"), statusLabel(row.getBoolean("enabled")),
            row.getBoolean("must_change_password"));
    private static final RowMapper<CustomerAccount> CUSTOMER = (row, index) -> new CustomerAccount(
            row.getString("id"), row.getString("username"), row.getString("nickname"), statusLabel(row.getBoolean("enabled")),
            row.getTimestamp("created_at").toInstant());
    private static final RowMapper<PublicShop> PUBLIC_SHOP = (row, index) ->
            new PublicShop(row.getString("id"), row.getString("name"));

    private final JdbcTemplate jdbc;

    PlatformRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Shop readShop(ResultSet row, boolean includeMerchant) throws SQLException {
        String status = statusLabel(row.getBoolean("enabled"));
        Timestamp changedAt = row.getTimestamp("last_status_at");
        StatusChange lastChange = changedAt == null ? null : new StatusChange(status, changedAt.toInstant(),
                row.getString("last_status_operator"), row.getString("last_status_reason"));
        Timestamp reviewedAt = row.getTimestamp("reviewed_at");
        return new Shop(
                row.getString("id"),
                row.getString("name"),
                status,
                row.getString("approval_status"),
                row.getString("review_reason"),
                row.getString("reviewed_by"),
                reviewedAt == null ? null : reviewedAt.toInstant(),
                includeMerchant ? row.getString("merchant_username") : null,
                row.getTimestamp("created_at").toInstant(),
                lastChange);
    }

    /** 按关键词、营业状态及审核状态动态查询店铺列表，确保审核状态筛选命中 {@code platform_shop_approval_idx} 索引。 */
    List<Shop> shops(String query, String status, String approvalStatus) {
        StringBuilder sql = new StringBuilder("SELECT ").append(SHOP_READ_COLUMNS)
                .append(" FROM platform_shop s WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (!"all".equals(approvalStatus)) {
            sql.append(" AND s.approval_status = ?");
            params.add(approvalStatus);
        }
        if (!"all".equals(status)) {
            sql.append(" AND s.enabled = ?");
            params.add("enabled".equals(status));
        }
        if (!query.isEmpty()) {
            sql.append(" AND (LOCATE(LOWER(?), LOWER(s.name)) > 0 OR LOCATE(LOWER(?), s.id) > 0)");
            params.add(query);
            params.add(query);
        }
        sql.append(" ORDER BY s.created_at DESC, s.id ASC");
        return jdbc.query(sql.toString(), SHOP_WITH_MERCHANT, params.toArray());
    }

    /**
     * 查询单个店铺详情。
     * 状态变更或审核前传入 {@code lock=true} 仅对 {@code platform_shop} 加 {@code FOR UPDATE} 行锁，
     * 避免联查或锁定 {@code platform_account} 引发 AB-BA 死锁。
     */
    Optional<Shop> shop(String id, boolean lock) {
        if (lock) {
            return jdbc.query("SELECT " + SHOP_LOCK_COLUMNS + " FROM platform_shop s WHERE s.id = ? FOR UPDATE",
                    SHOP_LOCKED, id).stream().findFirst();
        }
        return jdbc.query("SELECT " + SHOP_READ_COLUMNS + " FROM platform_shop s WHERE s.id = ?",
                SHOP_WITH_MERCHANT, id).stream().findFirst();
    }

    /** 查询所有已审核通过且营业中（{@code enabled = TRUE AND approval_status = 'approved'}）的公开店铺列表。 */
    List<PublicShop> publicShops() {
        return jdbc.query(
                "SELECT id, name FROM platform_shop WHERE enabled = TRUE AND approval_status = 'approved' ORDER BY id",
                PUBLIC_SHOP);
    }

    Optional<PublicShop> publicShop(String id) {
        return jdbc.query(
                "SELECT id, name FROM platform_shop WHERE id = ? AND enabled = TRUE AND approval_status = 'approved'",
                PUBLIC_SHOP, id).stream().findFirst();
    }

    /** 查询商家账号列表，采用 LEFT JOIN + COALESCE 保留尚未开店的商家账号并消除 SQL NULL 三值逻辑陷阱。 */
    List<MerchantAccount> merchantAccounts(String query, String status) {
        return jdbc.query("SELECT " + ACCOUNT_COLUMNS + """
                 FROM platform_account a LEFT JOIN platform_shop s ON s.id = a.shop_id
                 WHERE a.role = 'MERCHANT' AND (? = 'all' OR a.enabled = (? = 'enabled'))
                   AND (LOCATE(LOWER(?), a.username) > 0
                       OR LOCATE(LOWER(?), LOWER(COALESCE(s.name, ''))) > 0
                       OR LOCATE(LOWER(?), COALESCE(s.id, '')) > 0)
                 ORDER BY a.username
                """, ACCOUNT, status, status, query, query, query);
    }

    List<MerchantAccount> accountsForShop(String id) {
        return jdbc.query("SELECT " + ACCOUNT_COLUMNS + """
                 FROM platform_account a WHERE a.role = 'MERCHANT' AND a.shop_id = ?
                 ORDER BY a.username
                """, ACCOUNT, id);
    }

    Optional<MerchantAccount> merchantAccount(String username, boolean lock) {
        String sql = "SELECT " + ACCOUNT_COLUMNS + """
                 FROM platform_account a WHERE a.role = 'MERCHANT' AND a.username = ?
                """;
        return jdbc.query(lock ? sql + " FOR UPDATE" : sql, ACCOUNT, username).stream().findFirst();
    }

    List<CustomerAccount> customerAccounts(String query, String status, int limit, long offset) {
        return jdbc.query(CUSTOMER_SELECT + """
                WHERE (? = 'all' OR COALESCE(a.enabled, TRUE) = (? = 'enabled'))
                  AND (LOCATE(LOWER(?), c.username) > 0 OR LOCATE(LOWER(?), LOWER(c.nickname)) > 0)
                ORDER BY c.created_at DESC, c.id
                LIMIT ? OFFSET ?
                """, CUSTOMER, status, status, query, query, limit, offset);
    }

    Optional<CustomerAccount> lockCustomerAccount(String id) {
        return jdbc.query(CUSTOMER_SELECT + "WHERE c.id = ? FOR UPDATE", CUSTOMER, id).stream().findFirst();
    }

    /** 启停顾客账号：通过 UPSERT 维护访问控制扩展表，并自增 {@code session_version} 吊销其在线会话。 */
    void changeCustomerStatus(String id, boolean enabled) {
        jdbc.update("""
                INSERT INTO customer_account_access (customer_id, enabled, session_version) VALUES (?, ?, 1)
                ON DUPLICATE KEY UPDATE enabled = ?, session_version = session_version + 1
                """, id, enabled, enabled);
    }

    /** 重置顾客登录密码并递增 {@code session_version} 踢出旧会话。 */
    void resetCustomerPassword(String id, String hash) {
        jdbc.update("UPDATE customer_account SET password_hash = ? WHERE id = ?", hash, id);
        jdbc.update("""
                INSERT INTO customer_account_access (customer_id, session_version) VALUES (?, 1)
                ON DUPLICATE KEY UPDATE session_version = session_version + 1
                """, id);
    }

    Optional<String> accountRole(String username) {
        return jdbc.queryForList("SELECT role FROM platform_account WHERE username = ?", String.class, username)
                .stream().findFirst();
    }

    Optional<String> lockAccountRole(String username) {
        return jdbc.queryForList("SELECT role FROM platform_account WHERE username = ? FOR UPDATE", String.class, username)
                .stream().findFirst();
    }

    void insertShop(String id, String name) {
        jdbc.update(INSERT_SHOP, id, name);
    }

    /** 幂等初始化演示店铺（已存在时不覆盖商家后续修改过的店铺名称）。 */
    void initializeShop(String id, String name) {
        jdbc.update(INSERT_SHOP + " ON DUPLICATE KEY UPDATE id = id", id, name);
    }

    /** 新开店铺时创建初始商家账号，默认标记 {@code must_change_password = TRUE} 要求首次登录改密。 */
    void insertMerchant(String username, String shopId, String passwordHash) {
        jdbc.update(INSERT_ACCOUNT, username, shopId, "MERCHANT", passwordHash, true);
    }

    /** 商家自助注册创建未绑店账号，默认启用且不强制改密。 */
    void insertSelfRegisteredMerchant(String username, String passwordHash) {
        jdbc.update("""
                INSERT INTO platform_account (username, shop_id, role, password_hash, enabled, must_change_password)
                VALUES (?, NULL, 'MERCHANT', ?, TRUE, FALSE)
                """, username, passwordHash);
    }

    /** 商家自助申请开店：新建待审核且未启用的店铺记录。 */
    void insertPendingShop(String id, String name) {
        jdbc.update("INSERT INTO platform_shop (id, name, enabled, approval_status) VALUES (?, ?, FALSE, 'pending')",
                id, name);
    }

    /** 在事务内锁定商家账号行，返回当前绑定的 {@code shop_id}（未绑店时 {@code shopId == null}）。 */
    Optional<LockedMerchantAccount> lockMerchantAccount(String username) {
        return jdbc.query("""
                SELECT username, shop_id
                FROM platform_account
                WHERE username = ? AND role = 'MERCHANT' AND enabled = TRUE
                FOR UPDATE
                """, (row, index) -> new LockedMerchantAccount(row.getString("username"), row.getString("shop_id")),
                username).stream().findFirst();
    }

    int bindMerchantShop(String username, String shopId) {
        return jdbc.update("""
                UPDATE platform_account
                SET shop_id = ?
                WHERE username = ? AND role = 'MERCHANT' AND shop_id IS NULL
                """, shopId, username);
    }

    /** 仅锁定 {@code platform_shop} 检查审核状态，供已驳回店铺重提使用。 */
    Optional<String> lockShopApprovalStatus(String shopId) {
        return jdbc.queryForList("SELECT approval_status FROM platform_shop WHERE id = ? FOR UPDATE",
                String.class, shopId).stream().findFirst();
    }

    int resubmitRejectedShop(String shopId, String shopName) {
        return jdbc.update("""
                UPDATE platform_shop
                SET name = ?, approval_status = 'pending', enabled = FALSE,
                    review_reason = NULL, reviewed_by = NULL, reviewed_at = NULL
                WHERE id = ? AND approval_status = 'rejected'
                """, shopName, shopId);
    }

    Optional<OnboardingRecord> findOnboarding(String username) {
        return jdbc.query("""
                SELECT a.username, a.shop_id, a.enabled AS account_enabled,
                       s.name AS shop_name, s.enabled AS shop_enabled,
                       s.approval_status, s.review_reason, s.reviewed_at
                FROM platform_account a
                LEFT JOIN platform_shop s ON s.id = a.shop_id
                WHERE a.username = ? AND a.role = 'MERCHANT'
                """, (row, index) -> {
            String shopId = row.getString("shop_id");
            String approval = shopId == null ? "none" : row.getString("approval_status");
            boolean shopReady = row.getBoolean("account_enabled") && shopId != null
                    && "approved".equals(approval) && row.getBoolean("shop_enabled");
            Timestamp reviewedAt = row.getTimestamp("reviewed_at");
            return new OnboardingRecord(
                    row.getString("username"),
                    approval == null ? "none" : approval,
                    shopId,
                    row.getString("shop_name"),
                    shopReady,
                    row.getString("review_reason"),
                    reviewedAt == null ? null : reviewedAt.toInstant());
        }, username).stream().findFirst();
    }

    /** 启动引导时幂等创建演示商家或初始平台管理员账号（无需强制改密）。 */
    void initializeAccount(String username, String shopId, String role, String passwordHash) {
        jdbc.update(INSERT_ACCOUNT + " ON DUPLICATE KEY UPDATE username = username",
                username, shopId, role, passwordHash, false);
    }

    void renameShop(String id, String name) {
        jdbc.update("UPDATE platform_shop SET name = ? WHERE id = ?", name, id);
    }

    /** 平台审核通过店铺：启用店铺但不递增 {@code access_version}，使在线商家刷新即生效。 */
    int approveShop(String id, String operator) {
        return jdbc.update("""
                UPDATE platform_shop
                SET approval_status = 'approved', enabled = TRUE,
                    review_reason = NULL, reviewed_by = ?, reviewed_at = CURRENT_TIMESTAMP(6)
                WHERE id = ? AND approval_status = 'pending'
                """, operator, id);
    }

    /** 平台驳回店铺申请：记录驳回原因与审核人，不递增 {@code access_version}。 */
    int rejectShop(String id, String operator, String reason) {
        return jdbc.update("""
                UPDATE platform_shop
                SET approval_status = 'rejected', enabled = FALSE,
                    review_reason = ?, reviewed_by = ?, reviewed_at = CURRENT_TIMESTAMP(6)
                WHERE id = ? AND approval_status = 'pending'
                """, reason, operator, id);
    }

    /** 变更店铺营业状态：递增 {@code access_version} 使该店所有在线商家会话立即失效，并记录操作人与原因。 */
    void changeShopStatus(String id, boolean enabled, String operator, String reason) {
        jdbc.update("""
                UPDATE platform_shop
                SET enabled = ?, access_version = access_version + 1,
                    last_status_at = CURRENT_TIMESTAMP(6), last_status_operator = ?, last_status_reason = ?
                WHERE id = ?
                """, enabled, operator, reason, id);
    }

    /** 变更商家账号启停状态并递增 {@code session_version}。 */
    void changeAccountStatus(String username, boolean enabled) {
        jdbc.update("""
                UPDATE platform_account SET enabled = ?, session_version = session_version + 1
                WHERE username = ? AND role = 'MERCHANT'
                """, enabled, username);
    }

    /** 重置商家账号密码为临时密码，置位 {@code must_change_password = TRUE} 并递增 {@code session_version}。 */
    void resetAccountPassword(String username, String passwordHash) {
        jdbc.update("""
                UPDATE platform_account
                SET password_hash = ?, must_change_password = TRUE, session_version = session_version + 1
                WHERE username = ? AND role = 'MERCHANT'
                """, passwordHash, username);
    }

    /** 写入平台治理审计流水（{@code platform_audit}）。 */
    void recordOperation(String operation, String target, String operator, String reason) {
        jdbc.update("""
                INSERT INTO platform_audit (operation, target, operator, result, reason)
                VALUES (?, ?, ?, 'success', ?)
                """, operation, target, operator, reason);
    }

    private static String statusLabel(boolean enabled) {
        return enabled ? "enabled" : "disabled";
    }

    record LockedMerchantAccount(String username, String shopId) {}

    record OnboardingRecord(String username, String approvalStatus, String shopId, String shopName,
                            boolean shopReady, String reviewReason, Instant reviewedAt) {}
}
