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

@Service
public class PlatformService {
    private static final String ALL = "all";
    private static final String ENABLED = "enabled";
    private static final String DISABLED = "disabled";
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

    public List<PublicShop> publicShops() {
        return repository.publicShops();
    }

    public PublicShop requirePublicShop(String id) {
        return repository.publicShop(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "店铺暂不可用"));
    }

    public List<Shop> shops(String query, String status) {
        return repository.shops(validateQuery(query), validateStatus(status, true));
    }

    @Transactional(readOnly = true)
    public ShopDetail shop(String id) {
        return new ShopDetail(requireShop(id, false), repository.accountsForShop(id));
    }

    @Transactional
    public OpenedShop openShop(String id, String name, String username, String operator) {
        String shopId = trim(id).toLowerCase(Locale.ROOT);
        if (!SHOP_ID.matcher(shopId).matches()) {
            throw PlatformError.field("id", "店铺编号需为 1–32 位字母、数字或连字符，首尾须为字母或数字。");
        }
        String shopName = validateName(name);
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
        return new OpenedShop(requireShop(shopId, false), requireMerchant(merchant, false), temporaryPassword);
    }

    @Transactional
    public Shop renameShop(String id, String name) {
        String shopName = validateName(name);
        requireShop(id, true);
        repository.renameShop(id, shopName);
        return requireShop(id, false);
    }

    @Transactional
    public Shop changeShopStatus(String id, String requestedStatus, String reason, String operator) {
        String status = validateStatus(requestedStatus, false);
        boolean enabled = ENABLED.equals(status);
        String explanation = trim(reason);
        if (!enabled && explanation.isEmpty()) throw PlatformError.field("reason", "请填写停用原因。");
        if (length(explanation) > 200) throw PlatformError.field("reason", "状态变更原因最多 200 个字符。");
        if (explanation.isEmpty()) explanation = "恢复店铺营业";

        Shop current = requireShop(id, true);
        if (current.status().equals(status)) return current;
        repository.changeShopStatus(id, enabled, operator, explanation);
        repository.recordOperation(enabled ? "shop_restored" : "shop_disabled", id, operator, explanation);
        events.publishEvent(new PublicCatalogChanged(id));
        return requireShop(id, false);
    }

    public List<MerchantAccount> accounts(String query, String status) {
        return repository.merchantAccounts(validateQuery(query), validateStatus(status, true));
    }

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

    @Transactional
    public PasswordReset resetAccountPassword(String username, String operator) {
        String temporaryPassword = newTemporaryPassword();
        String hash = passwordEncoder.encode(temporaryPassword);
        requireMerchant(username, true);
        repository.resetAccountPassword(username, hash);
        repository.recordOperation("password_reset", username, operator, null);
        return new PasswordReset(temporaryPassword);
    }

    public CustomerPage customers(String query, String status, int page) {
        if (page < 0) throw PlatformError.field("page", "请选择有效的页码。");
        List<CustomerAccount> rows = repository.customerAccounts(validateQuery(query), validateStatus(status, true),
                CUSTOMER_PAGE_SIZE + 1, (long) page * CUSTOMER_PAGE_SIZE);
        boolean hasNext = rows.size() > CUSTOMER_PAGE_SIZE;
        return new CustomerPage(hasNext ? rows.subList(0, CUSTOMER_PAGE_SIZE) : rows, hasNext);
    }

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

    private static String validateName(String value) {
        String name = trim(value);
        if (name.isEmpty()) throw PlatformError.field("name", "请输入店铺名称。");
        if (length(name) > 50) throw PlatformError.field("name", "店铺名称最多 50 个字符。");
        return name;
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

    public record Shop(String id, String name, String status, Instant createdAt,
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
