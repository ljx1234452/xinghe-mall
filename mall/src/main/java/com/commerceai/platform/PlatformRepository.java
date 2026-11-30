package com.commerceai.platform;

import com.commerceai.platform.PlatformService.MerchantAccount;
import com.commerceai.platform.PlatformService.CustomerAccount;
import com.commerceai.platform.PlatformService.PublicShop;
import com.commerceai.platform.PlatformService.Shop;
import com.commerceai.platform.PlatformService.StatusChange;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * 平台治理持久化仓储。
 * 基于 {@link JdbcTemplate} 管理店铺（{@code platform_shop}）、平台/商家账号（{@code platform_account}）、
 * 顾客访问控制（{@code customer_account_access}）及治理操作审计日志（{@code platform_audit}）。
 * <p>
 * 关键不变量：任何启停店铺、启停账号或重置密码的写操作，均同步递增对应的 {@code access_version} 或 {@code session_version}，
 * 以配合安全过滤器实时吊销目标主体已建立的登录会话。
 */
@Repository
class PlatformRepository {
    private static final String SHOP_COLUMNS =
            "id, name, enabled, created_at, last_status_at, last_status_operator, last_status_reason";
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

    private static final RowMapper<Shop> SHOP = (row, index) -> {
        String status = statusLabel(row.getBoolean("enabled"));
        Timestamp changedAt = row.getTimestamp("last_status_at");
        StatusChange lastChange = changedAt == null ? null : new StatusChange(status, changedAt.toInstant(),
                row.getString("last_status_operator"), row.getString("last_status_reason"));
        return new Shop(row.getString("id"), row.getString("name"), status,
                row.getTimestamp("created_at").toInstant(), lastChange);
    };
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

    List<Shop> shops(String query, String status) {
        return jdbc.query("SELECT " + SHOP_COLUMNS + """
                 FROM platform_shop
                 WHERE (? = 'all' OR enabled = (? = 'enabled'))
                   AND (LOCATE(LOWER(?), LOWER(name)) > 0 OR LOCATE(LOWER(?), id) > 0)
                 ORDER BY created_at DESC, id
                """, SHOP, status, status, query, query);
    }

    /** 查询单个店铺详情；状态变更前传入 {@code lock=true} 加 {@code FOR UPDATE} 行锁串行化并发治理操作。 */
    Optional<Shop> shop(String id, boolean lock) {
        String sql = "SELECT " + SHOP_COLUMNS + " FROM platform_shop WHERE id = ?";
        return jdbc.query(lock ? sql + " FOR UPDATE" : sql, SHOP, id).stream().findFirst();
    }

    /** 查询所有营业中（{@code enabled = TRUE}）的公开店铺列表，供前台商城展示。 */
    List<PublicShop> publicShops() {
        return jdbc.query("SELECT id, name FROM platform_shop WHERE enabled = TRUE ORDER BY id", PUBLIC_SHOP);
    }

    Optional<PublicShop> publicShop(String id) {
        return jdbc.query("SELECT id, name FROM platform_shop WHERE id = ? AND enabled = TRUE", PUBLIC_SHOP, id)
                .stream().findFirst();
    }

    List<MerchantAccount> merchantAccounts(String query, String status) {
        return jdbc.query("SELECT " + ACCOUNT_COLUMNS + """
                 FROM platform_account a JOIN platform_shop s ON s.id = a.shop_id
                 WHERE a.role = 'MERCHANT' AND (? = 'all' OR a.enabled = (? = 'enabled'))
                   AND (LOCATE(LOWER(?), a.username) > 0 OR LOCATE(LOWER(?), LOWER(s.name)) > 0
                       OR LOCATE(LOWER(?), s.id) > 0)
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

    /** 启动引导时幂等创建演示商家或初始平台管理员账号（无需强制改密）。 */
    void initializeAccount(String username, String shopId, String role, String passwordHash) {
        jdbc.update(INSERT_ACCOUNT + " ON DUPLICATE KEY UPDATE username = username",
                username, shopId, role, passwordHash, false);
    }

    void renameShop(String id, String name) {
        jdbc.update("UPDATE platform_shop SET name = ? WHERE id = ?", name, id);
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
}
