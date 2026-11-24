package com.commerceai.platform;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

@Component
class PlatformBootstrap implements ApplicationRunner {
    private static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
    private static final String ADMIN_USERNAME = "XINGHE_PLATFORM_ADMIN_USERNAME";
    private static final String ADMIN_PASSWORD = "XINGHE_PLATFORM_ADMIN_PASSWORD";

    private final PlatformRepository repository;
    private final PasswordEncoder encoder;
    private final Environment environment;

    PlatformBootstrap(PlatformRepository repository, PasswordEncoder encoder, Environment environment) {
        this.repository = repository;
        this.encoder = encoder;
        this.environment = environment;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        migrateMerchant("a", "青屿文具");
        migrateMerchant("b", "山岚杂货");
        createInitialAdmin();
    }

    private void migrateMerchant(String shopId, String name) {
        repository.initializeShop(shopId, name);
        String username = "merchant-" + shopId;
        if (repository.accountRole(username).isEmpty()) {
            repository.initializeAccount(username, shopId, "MERCHANT", encoder.encode("demo-" + shopId));
        }
    }

    private void createInitialAdmin() {
        String configuredUsername = environment.getProperty(ADMIN_USERNAME, "");
        String password = environment.getProperty(ADMIN_PASSWORD, "");
        if (configuredUsername.isBlank() && password.isEmpty()) return;
        String username = PlatformService.canonicalUsername(configuredUsername);
        if (username == null) throw new IllegalStateException(ADMIN_USERNAME + " 必须是有效的管理员账号。");

        var existingRole = repository.accountRole(username);
        if (existingRole.isPresent()) {
            requireAdminRole(existingRole.get());
            return;
        }
        if (password.isBlank() || password.codePointCount(0, password.length()) < 12
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException(ADMIN_PASSWORD + " 至少需要 12 个字符，UTF-8 编码不得超过 72 字节。");
        }
        repository.initializeAccount(username, null, PLATFORM_ADMIN, encoder.encode(password));
        requireAdminRole(repository.lockAccountRole(username).orElseThrow());
    }

    private static void requireAdminRole(String role) {
        if (!PLATFORM_ADMIN.equals(role)) {
            throw new IllegalStateException(ADMIN_USERNAME + " 已被商家账号使用。");
        }
    }
}
