package com.commerceai.platform;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

/**
 * 平台启动初始化引导器（{@link ApplicationRunner}）。
 * <p>
 * 应用启动时在单个事务内幂等完成两项初始化：
 * 1. 仅在 {@code demo} profile 初始化内置演示店铺及其默认商家账号；
 * 2. 读取环境变量 {@code XINGHE_PLATFORM_ADMIN_USERNAME} / {@code XINGHE_PLATFORM_ADMIN_PASSWORD} 引导首个平台管理员账号，
 *    校验密码强度（12 字符以上且不超过 BCrypt 72 字节上限），并通过悲观锁确认该用户名未被商家角色占用。
 */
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
        if (environment.matchesProfiles("demo")) {
            initializeDemoMerchant("a", "青屿文具");
            initializeDemoMerchant("b", "山岚杂货");
        }
        createInitialAdmin();
    }

    private void initializeDemoMerchant(String shopId, String name) {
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
