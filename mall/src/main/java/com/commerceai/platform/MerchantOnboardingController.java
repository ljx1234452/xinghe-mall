package com.commerceai.platform;

import com.commerceai.platform.MerchantOnboardingService.OnboardingState;
import com.commerceai.platform.MerchantOnboardingService.RegisteredMerchant;
import com.commerceai.security.AccountCredentialsRepository;
import com.commerceai.security.MerchantIdentity;
import com.commerceai.security.MerchantSessionSupport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商家自助注册与店铺入驻申请控制器。
 * <ul>
 *   <li>{@code POST /api/merchant/register}：公开接口（需携带商家端 CSRF 令牌），注册未绑店商家账号；</li>
 *   <li>{@code GET /api/merchant/onboarding}：查询当前登录商家的入驻与审核状态；</li>
 *   <li>{@code POST /api/merchant/onboarding/shop}：未开店商家提交开店申请，事务提交后无缝刷新当前会话主体；</li>
 *   <li>{@code PUT /api/merchant/onboarding/shop}：被驳回商家修改店铺名称后重新提交审核（店铺编号不可改）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/merchant")
public class MerchantOnboardingController {
    private final MerchantOnboardingService onboarding;
    private final AccountCredentialsRepository accounts;

    public MerchantOnboardingController(MerchantOnboardingService onboarding, AccountCredentialsRepository accounts) {
        this.onboarding = onboarding;
        this.accounts = accounts;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisteredMerchant> register(@RequestBody RegisterRequest request) {
        RegisteredMerchant created = onboarding.register(
                request == null ? null : request.username(),
                request == null ? null : request.password());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(created);
    }

    @GetMapping("/onboarding")
    public ResponseEntity<OnboardingState> onboardingState(HttpServletRequest request) {
        var merchant = MerchantIdentity.require(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(onboarding.state(merchant.username()));
    }

    @PostMapping("/onboarding/shop")
    public ResponseEntity<OnboardingState> applyShop(@RequestBody ApplyShopRequest body,
                                                     HttpServletRequest request, HttpServletResponse response) {
        var merchant = MerchantIdentity.require(request);
        OnboardingState state = onboarding.applyShop(
                merchant.username(),
                body == null ? null : body.shopId(),
                body == null ? null : body.shopName());
        // 严格在 @Transactional 提交返回后再刷新 Session Principal，防止事务回滚残留脏 shopId
        accounts.findAccess(merchant.username())
                .ifPresent(access -> MerchantSessionSupport.refreshPrincipal(request, response, access));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(state);
    }

    @PutMapping("/onboarding/shop")
    public ResponseEntity<OnboardingState> resubmitShop(@RequestBody ResubmitShopRequest body,
                                                        HttpServletRequest request) {
        var merchant = MerchantIdentity.require(request);
        if (merchant.tenantId() == null) {
            throw PlatformError.conflict(null, "请先提交开店申请。");
        }
        OnboardingState state = onboarding.resubmitShop(
                merchant.username(),
                merchant.tenantId(),
                body == null ? null : body.shopName());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(state);
    }

    @ExceptionHandler(PlatformError.class)
    ResponseEntity<ProblemDetail> platformError(PlatformError error) {
        ProblemDetail problem = error.problem();
        return ResponseEntity.status(problem.getStatus()).cacheControl(CacheControl.noStore()).body(problem);
    }

    public record RegisterRequest(String username, String password) {
        @Override
        public String toString() {
            return "RegisterRequest[username=" + username + ", password=[PROTECTED]]";
        }
    }

    public record ApplyShopRequest(String shopId, String shopName) {}

    public record ResubmitShopRequest(String shopName) {}
}
