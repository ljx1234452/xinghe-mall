package com.commerceai.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

@Repository
public class AccountCredentialsRepository {
    private static final String ACCESS_COLUMNS = """
            a.username, a.shop_id, a.role, a.enabled, a.must_change_password, a.session_version,
            s.name AS shop_name, s.enabled AS shop_enabled, s.access_version AS shop_access_version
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

    public Optional<Access> findAccess(String username) {
        return jdbc.query("SELECT " + ACCESS_COLUMNS + ACCOUNT_BY_USERNAME,
                (row, index) -> readAccess(row), username).stream().findFirst();
    }

    Optional<Credentials> findCredentials(String username) {
        return jdbc.query("SELECT a.password_hash, " + ACCESS_COLUMNS + ACCOUNT_BY_USERNAME,
                (row, index) -> new Credentials(readAccess(row), row.getString("password_hash")), username)
                .stream().findFirst();
    }

    boolean replacePassword(MerchantIdentity merchant, String passwordHash) {
        return jdbc.update("""
                UPDATE platform_account a
                JOIN platform_shop s ON s.id = a.shop_id
                SET a.password_hash = ?, a.must_change_password = FALSE, a.session_version = a.session_version + 1
                WHERE a.username = ? AND a.shop_id = ? AND a.role = 'MERCHANT'
                    AND a.enabled = TRUE AND a.must_change_password = ? AND a.session_version = ?
                    AND s.enabled = TRUE AND s.access_version = ?
                """, passwordHash, merchant.username(), merchant.tenantId(), merchant.mustChangePassword(),
                merchant.sessionVersion(), merchant.shopAccessVersion()) == 1;
    }

    private static Access readAccess(ResultSet row) throws SQLException {
        return new Access(row.getString("username"), row.getString("shop_id"), row.getString("shop_name"),
                row.getString("role"), row.getBoolean("enabled"), row.getBoolean("shop_enabled"),
                row.getBoolean("must_change_password"), row.getLong("session_version"), row.getLong("shop_access_version"));
    }

    public record Access(String username, String shopId, String shopName, String role, boolean enabled,
                         boolean shopEnabled, boolean mustChangePassword, long sessionVersion, long shopAccessVersion) {
        public static final String MERCHANT = "MERCHANT";
        public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";

        boolean canSignIn() {
            if (!enabled) return false;
            return switch (role) {
                case MERCHANT -> shopId != null && shopEnabled;
                case PLATFORM_ADMIN -> shopId == null;
                default -> false;
            };
        }
    }

    record Credentials(Access access, String passwordHash) {}
}
