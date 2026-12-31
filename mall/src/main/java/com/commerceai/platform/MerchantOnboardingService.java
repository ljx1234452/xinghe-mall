package com.commerceai.platform;

import com.commerceai.security.SecurityConfig;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * 商家自助注册与店铺入驻申请服务。
 * <p>
 * 覆盖：
 * 1. 自助注册未绑店商家账号（支持非空白且 UTF-8 <= 72 字节密码，用户名唯一性由主键拦截）；
 * 2. 查询当前商家入驻与审核状态；
 * 3. 提交开店申请（事务内行锁校验未绑店 -> 新建待审核店铺 -> 绑定 {@code shop_id}）；
 * 4. 被驳回后仅允许修改店铺名称重新提交审核（店铺编号不可变更）。
 */
@Service
public class MerchantOnboardingService {
    private final PlatformRepository repository;
    private final PasswordEncoder passwordEncoder;

    MerchantOnboardingService(PlatformRepository repository, PasswordEncoder passwordEncoder) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
    }

    /** 商家自助注册账号（不自动登录，未绑定店铺，默认启用且不要求首次强制改密）。 */
    @Transactional
    public RegisteredMerchant register(String rawUsername, String password) {
        String username = PlatformService.canonicalUsername(rawUsername);
        if (username == null) {
            throw PlatformError.field("username", "商家账号需为 3–40 位字母、数字、句点、下划线或连字符，并以字母或数字开头。");
        }
        if (password == null || password.isBlank() || !SecurityConfig.fitsPasswordEncoding(password)) {
            throw PlatformError.field("password", "请输入密码，不得为空白且不得超过 72 字节。");
        }
        String hash = passwordEncoder.encode(password);
        try {
            repository.insertSelfRegisteredMerchant(username, hash);
        } catch (DuplicateKeyException error) {
            throw PlatformError.conflict("username", "该商家账号已存在。");
        }
        return new RegisteredMerchant(username);
    }

    /** 读取指定商家的最新入驻与审核进度。 */
    @Transactional(readOnly = true)
    public OnboardingState state(String username) {
        return repository.findOnboarding(username)
                .map(MerchantOnboardingService::toState)
                .orElseThrow(() -> PlatformError.notFound("找不到该商家账号。"));
    }

    /**
     * 未开店商家提交开店申请：
     * 事务内锁定商家账号行校验 {@code shop_id IS NULL}，创建 {@code approval_status='pending', enabled=FALSE} 的店铺并绑定。
     * 注意：会话 {@code AccountPrincipal} 刷新必须由 Controller 在本事务提交返回后执行。
     */
    @Transactional
    public OnboardingState applyShop(String username, String rawShopId, String rawShopName) {
        String shopId = PlatformService.validateShopId(rawShopId, "shopId");
        String shopName = PlatformService.validateName(rawShopName, "shopName");

        var locked = repository.lockMerchantAccount(username)
                .orElseThrow(() -> PlatformError.notFound("找不到该商家账号。"));
        if (locked.shopId() != null) {
            throw PlatformError.conflict(null, "当前账号已提交过开店申请，无法重复创建店铺。");
        }
        try {
            repository.insertPendingShop(shopId, shopName);
        } catch (DuplicateKeyException error) {
            throw PlatformError.conflict("shopId", "该店铺编号已存在。");
        }
        if (repository.bindMerchantShop(username, shopId) != 1) {
            throw PlatformError.conflict(null, "当前账号已提交过开店申请，无法重复创建店铺。");
        }
        return state(username);
    }

    /**
     * 被驳回店铺修改店铺名称并重新提交审核：
     * 仅锁定 {@code platform_shop}，禁止更改店铺编号，重置审核元数据并回到 {@code pending} 队列。
     */
    @Transactional
    public OnboardingState resubmitShop(String username, String shopId, String rawShopName) {
        if (shopId == null || shopId.isBlank()) {
            throw PlatformError.conflict(null, "请先提交开店申请。");
        }
        String shopName = PlatformService.validateName(rawShopName, "shopName");
        String approvalStatus = repository.lockShopApprovalStatus(shopId)
                .orElseThrow(() -> PlatformError.notFound("找不到该店铺。"));
        if (!PlatformService.REJECTED.equals(approvalStatus)) {
            throw PlatformError.conflict(null, "仅已驳回的店铺申请允许修改后重新提交。");
        }
        if (repository.resubmitRejectedShop(shopId, shopName) != 1) {
            throw PlatformError.conflict(null, "店铺审核状态已变更，请刷新后重试。");
        }
        return state(username);
    }

    private static OnboardingState toState(PlatformRepository.OnboardingRecord record) {
        return new OnboardingState(record.username(), record.approvalStatus(), record.shopId(),
                record.shopName(), record.shopReady(), record.reviewReason(), record.reviewedAt());
    }

    public record RegisteredMerchant(String username) {}

    public record OnboardingState(String username, String approvalStatus, String shopId, String shopName,
                                  boolean shopReady, String reviewReason, Instant reviewedAt) {}
}
