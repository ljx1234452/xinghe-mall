package com.commerceai.platform;

import com.commerceai.platform.PlatformService.MerchantAccount;
import com.commerceai.platform.PlatformService.CustomerAccount;
import com.commerceai.platform.PlatformService.CustomerPage;
import com.commerceai.platform.PlatformService.CustomerPasswordReset;
import com.commerceai.platform.PlatformService.OpenedShop;
import com.commerceai.platform.PlatformService.PasswordReset;
import com.commerceai.platform.PlatformService.Shop;
import com.commerceai.platform.PlatformService.ShopDetail;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

/**
 * 平台治理后台 REST 控制器（{@code /api/platform}，仅限 {@code ROLE_PLATFORM_ADMIN} 访问）。
 * 提供店铺开设/改名/启停、商家账号启停与密码重置、顾客账号分页检索/启停/密码重置等治理能力；
 * 涉及一次性临时密码下发或实时客户列表的接口均显式禁止响应缓存（{@code no-store}）。
 */
@RestController
@RequestMapping("/api/platform")
public class PlatformController {
    private final PlatformService platform;

    public PlatformController(PlatformService platform) {
        this.platform = platform;
    }

    @GetMapping("/shops")
    public List<Shop> shops(@RequestParam(name = "q", defaultValue = "") String query,
                            @RequestParam(defaultValue = "all") String status,
                            @RequestParam(defaultValue = "all") String approvalStatus) {
        return platform.shops(query, status, approvalStatus);
    }

    @GetMapping("/shops/{id}")
    public ShopDetail shop(@PathVariable String id) {
        return platform.shop(id);
    }

    @PostMapping("/shops")
    public ResponseEntity<OpenedShop> openShop(@RequestBody OpenShop request, Principal operator) {
        OpenedShop result = platform.openShop(request.id(), request.name(), request.username(), operator.getName());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
    }

    @PutMapping("/shops/{id}/name")
    public Shop renameShop(@PathVariable String id, @RequestBody RenameShop request) {
        return platform.renameShop(id, request.name());
    }

    @PutMapping("/shops/{id}/status")
    public Shop changeShopStatus(@PathVariable String id, @RequestBody ShopStatus request, Principal operator) {
        return platform.changeShopStatus(id, request.status(), request.reason(), operator.getName());
    }

    @PostMapping("/shops/{id}/approve")
    public Shop approveShop(@PathVariable String id, Principal operator) {
        return platform.approveShop(id, operator.getName());
    }

    @PostMapping("/shops/{id}/reject")
    public Shop rejectShop(@PathVariable String id, @RequestBody RejectShop request, Principal operator) {
        return platform.rejectShop(id, request.reason(), operator.getName());
    }

    @GetMapping("/accounts")
    public List<MerchantAccount> accounts(@RequestParam(name = "q", defaultValue = "") String query,
                                          @RequestParam(defaultValue = "all") String status) {
        return platform.accounts(query, status);
    }

    @PutMapping("/accounts/{username}/status")
    public MerchantAccount changeAccountStatus(@PathVariable String username, @RequestBody AccountStatus request,
                                               Principal operator) {
        return platform.changeAccountStatus(username, request.status(), operator.getName());
    }

    @PostMapping("/accounts/{username}/password-reset")
    public ResponseEntity<PasswordReset> resetAccountPassword(@PathVariable String username, Principal operator) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(platform.resetAccountPassword(username, operator.getName()));
    }

    @GetMapping("/customers")
    public ResponseEntity<CustomerPage> customers(@RequestParam(name = "q", defaultValue = "") String query,
                                                   @RequestParam(defaultValue = "all") String status,
                                                   @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(platform.customers(query, status, page));
    }

    @PutMapping("/customers/{id}/status")
    public CustomerAccount changeCustomerStatus(@PathVariable String id, @RequestBody AccountStatus request, Principal operator) {
        return platform.changeCustomerStatus(id, request.status(), operator.getName());
    }

    @PostMapping("/customers/{id}/password-reset")
    public ResponseEntity<CustomerPasswordReset> resetCustomerPassword(@PathVariable String id, Principal operator) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(platform.resetCustomerPassword(id, operator.getName()));
    }

    @ExceptionHandler(PlatformError.class)
    ProblemDetail platformError(PlatformError error) {
        return error.problem();
    }

    public record OpenShop(String id, String name, String username) {}

    public record RenameShop(String name) {}

    public record ShopStatus(String status, String reason) {}

    public record RejectShop(String reason) {}

    public record AccountStatus(String status) {}
}
