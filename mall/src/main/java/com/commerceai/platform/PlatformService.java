package com.commerceai.platform;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.commerceai.product.PublicCatalogChanged;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 平台治理核心领域服务。
 * <p>
 * 负责店铺生命周期管理（开店、改名、启停）、商家与顾客账号治理（启停、密码重置）及审计记录：
 * - 开店与重置密码时通过 {@link SecureRandom} 生成高熵一次性临时密码（{@code Xh-} 前缀 + 18 字节 URL-Safe Base64），
 *   并在返回值 {@code toString()} 中脱敏，防止日志泄露；
 * - 店铺启停不仅递增 {@code access_version} 踢下线商家会话，还发布 {@link PublicCatalogChanged} 事件触发事务提交后清理公开商品缓存；
 * - 顾客分页采用 {@code pageSize + 1} 探针策略免 COUNT 查询判断是否存在下一页。
 */
@Service
public class PlatformService {
    private static final String ALL = "all";
    private static final String ENABLED = "enabled";
    private static final String DISABLED = "disabled";
    static final String PENDING = "pending";
    static final String APPROVED = "approved";
    static final String REJECTED = "rejected";
    private static final int CUSTOMER_PAGE_SIZE = 25;
    private static final Pattern SHOP_ID = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?");
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._-]{2,39}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PlatformRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher events;

    PlatformService(PlatformRepository repository, PasswordEncoder passwordEncoder, ApplicationEventPublisher events) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.events = events;
    }

    /** 获取全部营业中的公开店铺列表。 */
    public List<PublicShop> publicShops() {
        return repository.publicShops();
    }

    /** 校验并返回营业中的公开店铺，不存在或已停业时抛出 404。 */
    public PublicShop requirePublicShop(String id) {
        return repository.publicShop(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "店铺暂不可用"));
    }

    public List<Shop> shops(String query, String status) {
        return shops(query, status, ALL);
    }

    public List<Shop> shops(String query, String status, String approvalStatus) {
        return repository.shops(validateQuery(query), validateStatus(status, true), validateApprovalStatus(approvalStatus));
    }

    @Transactional(readOnly = true)
    public ShopDetail shop(String id) {
        return new ShopDetail(requireShop(id, false), repository.accountsForShop(id));
    }

    /**
     * 开设新店铺并同步创建绑定的初始商家账号：
     * 校验店铺 ID 与商家用户名格式，签发一次性临时密码（首次登录须强制改密），并写入 {@code shop_opened} 审计流水。
     */
    @Transactional
    public OpenedShop openShop(String id, String name, String username, String operator) {
        String shopId = validateShopId(id, "id");
        String shopName = validateName(name, "name");
        String merchant = canonicalUsername(username);
        if (merchant == null) {
            throw PlatformError.field("username", "商家账号需为 3–40 位字母、数字、句点、下划线或连字符，并以字母或数字开头。");
        }
        String temporaryPassword = newTemporaryPassword();
        String hash = passwordEncoder.encode(temporaryPassword);

        try {
            repository.insertShop(shopId, shopName);
        } catch (DuplicateKeyException error) {
            throw PlatformError.conflict("id", "该店铺编号已存在。");
        }
        try {
            repository.insertMerchant(merchant, shopId, hash);
        } catch (DuplicateKeyException error) {
            throw PlatformError.conflict("username", "该商家账号已存在。");
        }
        repository.recordOperation("shop_opened", shopId, operator, null);
        events.publishEvent(new PublicCatalogChanged(shopId));
        return new OpenedShop(requireShop(shopId, false), requireMerchant(merchant, false), temporaryPassword);
    }

    @Transactional
    public Shop renameShop(String id, String name) {
        String shopName = validateName(name, "name");
        requireShop(id, true);
        repository.renameShop(id, shopName);
        events.publishEvent(new PublicCatalogChanged(id));
        return requireShop(id, false);
    }

    /**
     * 审核通过待审核店铺：启用店铺（不递增 {@code access_version}），写入 {@code shop_approved} 审计并刷新公开目录缓存。
     */
    @Transactional
    public Shop approveShop(String id, String operator) {
        Shop current = requireShop(id, true);
        if (!PENDING.equals(current.approvalStatus())) {
            throw PlatformError.conflict(null, "仅待审核的店铺可执行审核通过操作。");
        }
        if (repository.approveShop(id, operator) != 1) {
            throw PlatformError.conflict(null, "店铺审核状态已变更，请刷新后重试。");
        }
        repository.recordOperation("shop_approved", id, operator, null);
        events.publishEvent(new PublicCatalogChanged(id));
        return requireShop(id, false);
    }

    /**
     * 驳回待审核店铺：必须填写 1–200 字符驳回原因，写入 {@code shop_rejected} 审计，不递增 {@code access_version}。
     */
    @Transactional
    public Shop rejectShop(String id, String reason, String operator) {
        String explanation = trim(reason);
        if (explanation.isEmpty()) throw PlatformError.field("reason", "请填写驳回原因。");
        if (length(explanation) > 200) throw PlatformError.field("reason", "驳回原因最多 200 个字符。");
        Shop current = requireShop(id, true);
        if (!PENDING.equals(current.approvalStatus())) {
            throw PlatformError.conflict(null, "仅待审核的店铺可执行驳回操作。");
        }
        if (repository.rejectShop(id, operator, explanation) != 1) {
            throw PlatformError.conflict(null, "店铺审核状态已变更，请刷新后重试。");
        }
        repository.recordOperation("shop_rejected", id, operator, explanation);
        return requireShop(id, false);
    }

    /**
     * 启用或停用店铺：仅允许操作已审核通过（{@code approved}）的店铺；停店必须填写原因，加行锁防并发冲突，
     * 更新后写入审计日志并发布 {@link PublicCatalogChanged} 刷新公开目录缓存。
     */
    @Transactional
    public Shop changeShopStatus(String id, String requestedStatus, String reason, String operator) {
        String status = validateStatus(requestedStatus, false);
        boolean enabled = ENABLED.equals(status);
        String explanation = trim(reason);
        if (!enabled && explanation.isEmpty()) throw PlatformError.field("reason", "请填写停用原因。");
        if (length(explanation) > 200) throw PlatformError.field("reason", "状态变更原因最多 200 个字符。");
        if (explanation.isEmpty()) explanation = "恢复店铺营业";

        Shop current = requireShop(id, true);
        if (!APPROVED.equals(current.approvalStatus())) {
            throw PlatformError.conflict(null, "仅已通过审核的店铺可执行启用或停用操作。");
        }
        if (current.status().equals(status)) return requireShop(id, false);
        repository.changeShopStatus(id, enabled, operator, explanation);
        repository.recordOperation(enabled ? "shop_restored" : "shop_disabled", id, operator, explanation);
        events.publishEvent(new PublicCatalogChanged(id));
        return requireShop(id, false);
    }

    public List<MerchantAccount> accounts(String query, String status) {
        return repository.merchantAccounts(validateQuery(query), validateStatus(status, true));
    }

    /** 启用或停用商家账号（加行锁，变更后递增 {@code session_version} 实时踢出在线会话并记录审计）。 */
    @Transactional
    public MerchantAccount changeAccountStatus(String username, String requestedStatus, String operator) {
        String status = validateStatus(requestedStatus, false);
        MerchantAccount current = requireMerchant(username, true);
        if (current.status().equals(status)) return current;
        boolean enabled = ENABLED.equals(status);
        repository.changeAccountStatus(username, enabled);
        repository.recordOperation(enabled ? "account_restored" : "account_disabled", username, operator, null);
        return requireMerchant(username, false);
    }

    /** 重置商家账号密码为一次性临时密码，强制其下次登录修改密码并吊销既有会话。 */
    @Transactional
    public PasswordReset resetAccountPassword(String username, String operator) {
        String temporaryPassword = newTemporaryPassword();
        String hash = passwordEncoder.encode(temporaryPassword);
        requireMerchant(username, true);
        repository.resetAccountPassword(username, hash);
        repository.recordOperation("password_reset", username, operator, null);
        return new PasswordReset(temporaryPassword);
    }

    /** 分页检索顾客账号列表，多取 1 条记录以无额外 COUNT 开销判定 {@code hasNext}。 */
    public CustomerPage customers(String query, String status, int page) {
        if (page < 0) throw PlatformError.field("page", "请选择有效的页码。");
        List<CustomerAccount> rows = repository.customerAccounts(validateQuery(query), validateStatus(status, true),
                CUSTOMER_PAGE_SIZE + 1, (long) page * CUSTOMER_PAGE_SIZE);
        boolean hasNext = rows.size() > CUSTOMER_PAGE_SIZE;
        return new CustomerPage(hasNext ? rows.subList(0, CUSTOMER_PAGE_SIZE) : rows, hasNext);
    }

    /** 启用或停用顾客账号，递增其 {@code session_version} 使在线顾客会话失效并记录审计。 */
    @Transactional
    public CustomerAccount changeCustomerStatus(String id, String requestedStatus, String operator) {
        String status = validateStatus(requestedStatus, false);
        CustomerAccount current = requireCustomer(id);
        if (current.status().equals(status)) return current;
        boolean enabled = ENABLED.equals(status);
        repository.changeCustomerStatus(id, enabled);
        repository.recordOperation(enabled ? "customer_restored" : "customer_disabled", current.username(), operator, null);
        return new CustomerAccount(id, current.username(), current.nickname(), status, current.createdAt());
    }

    /** 重置顾客账号密码为临时密码，递增其 {@code session_version} 并写入审计记录。 */
    @Transactional
    public CustomerPasswordReset resetCustomerPassword(String id, String operator) {
        String password = newTemporaryPassword();
        String hash = passwordEncoder.encode(password);
        CustomerAccount customer = requireCustomer(id);
        repository.resetCustomerPassword(id, hash);
        repository.recordOperation("customer_password_reset", customer.username(), operator, null);
        return new CustomerPasswordReset(password);
    }

    private CustomerAccount requireCustomer(String id) {
        return repository.lockCustomerAccount(id).orElseThrow(() -> PlatformError.notFound("找不到该顾客账号。"));
    }

    private Shop requireShop(String id, boolean lock) {
        return repository.shop(id, lock).orElseThrow(() -> PlatformError.notFound("找不到该店铺。"));
    }

    private MerchantAccount requireMerchant(String username, boolean lock) {
        return repository.merchantAccount(username, lock)
                .orElseThrow(() -> PlatformError.notFound("找不到该商家账号。"));
    }

    static String canonicalUsername(String value) {
        String username = trim(value).toLowerCase(Locale.ROOT);
        return USERNAME.matcher(username).matches() ? username : null;
    }

    static String validateShopId(String value, String field) {
        String shopId = trim(value).toLowerCase(Locale.ROOT);
        if (!SHOP_ID.matcher(shopId).matches()) {
            throw PlatformError.field(field, "店铺编号需为 1–32 位字母、数字或连字符，首尾须为字母或数字。");
        }
        return shopId;
    }

    static String validateName(String value, String field) {
        String name = trim(value);
        if (name.isEmpty()) throw PlatformError.field(field, "请输入店铺名称。");
        if (length(name) > 50) throw PlatformError.field(field, "店铺名称最多 50 个字符。");
        return name;
    }

    private static String validateApprovalStatus(String value) {
        if (ALL.equals(value) || PENDING.equals(value) || APPROVED.equals(value) || REJECTED.equals(value)) return value;
        throw PlatformError.field("approvalStatus", "请选择有效的审核状态。");
    }

    private static String validateStatus(String value, boolean allowAll) {
        if (ENABLED.equals(value) || DISABLED.equals(value) || (allowAll && ALL.equals(value))) return value;
        throw PlatformError.field("status", "请选择有效的状态。");
    }

    private static String validateQuery(String value) {
        String query = trim(value);
        if (length(query) > 120) throw PlatformError.field("q", "搜索关键词最多 120 个字符。");
        return query;
    }

    private static int length(String value) {
        return value.codePointCount(0, value.length());
    }

    private static String trim(String value) {
        return value == null ? "" : value.strip();
    }

    private static String newTemporaryPassword() {
        byte[] random = new byte[18];
        RANDOM.nextBytes(random);
        return "Xh-" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    public record PublicShop(String id, String name) {}

    public record Shop(String id, String name, String status, String approvalStatus,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String reviewReason,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String reviewedBy,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Instant reviewedAt,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String merchantUsername,
                       Instant createdAt,
                       @JsonInclude(JsonInclude.Include.NON_NULL) StatusChange lastChange) {}

    public record StatusChange(String status, Instant at, String operator, String reason) {}

    public record MerchantAccount(String username, String shopId, String status, boolean mustChangePassword) {}

    public record CustomerAccount(String id, String username, String nickname, String status, Instant createdAt) {}

    public record CustomerPage(List<CustomerAccount> accounts, boolean hasNext) {}

    public record CustomerPasswordReset(String newPassword) {
        @Override
        public String toString() {
            return "CustomerPasswordReset[completed]";
        }
    }

    public record ShopDetail(Shop shop, List<MerchantAccount> accounts) {}

    public record OpenedShop(Shop shop, MerchantAccount account, String temporaryPassword) {
        @Override
        public String toString() {
            return "OpenedShop[shop=" + shop + ", account=" + account + "]";
        }
    }

    public record PasswordReset(String temporaryPassword) {
        @Override
        public String toString() {
            return "PasswordReset[completed]";
        }
    }
}
