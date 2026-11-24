package com.commerceai.order;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Repository
public class CustomerAccounts {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;

    public CustomerAccounts(JdbcTemplate jdbc, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.passwords = passwords;
    }

    public UserDetails loadUserByUsername(String username) {
        return jdbc.query("""
                SELECT c.id, c.password_hash, COALESCE(a.enabled, TRUE) AS enabled, COALESCE(a.session_version, 0) AS version
                FROM customer_account c LEFT JOIN customer_account_access a ON a.customer_id = c.id
                WHERE c.username = ?
                """,
                (row, index) -> new CustomerLogin(row.getString("id"), row.getString("password_hash"),
                        row.getBoolean("enabled"), row.getLong("version")),
                normalize(username)).stream().findFirst().orElseThrow(() -> new UsernameNotFoundException("顾客账号不存在"));
    }

    public boolean sessionActive(Object principal) {
        if (!(principal instanceof CustomerLogin login)) return false;
        return !jdbc.query("""
                SELECT c.id
                FROM customer_account c LEFT JOIN customer_account_access a ON a.customer_id = c.id
                WHERE c.id = ? AND COALESCE(a.enabled, TRUE) AND COALESCE(a.session_version, 0) = ?
                """, (row, index) -> row.getString("id"), login.getUsername(), login.version).isEmpty();
    }

    private static final class CustomerLogin extends User {
        @Serial
        private static final long serialVersionUID = 1L;
        private final long version;

        private CustomerLogin(String id, String password, boolean enabled, long version) {
            super(id, password, enabled, true, true, true, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
            this.version = version;
        }
    }

    void register(String username, String nickname, String password) {
        String name = normalize(username);
        String display = nickname == null ? "" : nickname.strip();
        if (!name.matches("[a-z0-9_.-]{3,32}") || display.isEmpty() || display.codePointCount(0, display.length()) > 24
                || password == null || password.isBlank() || password.codePointCount(0, password.length()) < 8
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对用户名、昵称和密码。密码至少 8 个字符，且不超过 72 字节。");
        }
        try {
            jdbc.update("INSERT INTO customer_account (id, username, nickname, password_hash) VALUES (?, ?, ?, ?)",
                    UUID.randomUUID().toString(), name, display, passwords.encode(password));
        } catch (DuplicateKeyException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该用户名已注册，请登录。");
        }
    }

    String nickname(String id) {
        return jdbc.query("SELECT nickname FROM customer_account WHERE id = ?", (row, index) -> row.getString(1), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }

    private static String normalize(String username) {
        return username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
    }
}
