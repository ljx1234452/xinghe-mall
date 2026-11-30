package com.commerceai.order;

import com.commerceai.security.MerchantIdentity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 商家端智能客服知识库与服务开关配置控制器（{@code /api/merchant/assistant}）。
 *
 * <p>通过 {@link MerchantIdentity#require} 严格绑定商家租户 {@code shopId}，覆盖店铺政策草稿保存、索引失败重试、
 * 发布前强制试聊验证（{@code /preview}）、正式发布（{@code /publish}）及客服总开关切换全流程。
 */
@RestController
@RequestMapping("/api/merchant/assistant")
class ShopAssistantController {
    private final ShopAssistantPolicies policies;

    ShopAssistantController(ShopAssistantPolicies policies) {
        this.policies = policies;
    }

    /** 获取当前店铺智能客服启用状态、线上生效版本号及最新编辑草稿详情。 */
    @GetMapping
    ResponseEntity<ShopAssistantPolicies.State> state(HttpServletRequest request) {
        return noStore(policies.state(MerchantIdentity.require(request).tenantId()));
    }

    /** 保存店铺政策与 FAQ 草稿（基于 {@code expectedDraftId} 乐观并发控制，保存后触发后台异步构建知识索引）。 */
    @PutMapping("/draft")
    ResponseEntity<ShopAssistantPolicies.State> save(HttpServletRequest request, @RequestBody ShopAssistantPolicies.Save input) {
        return noStore(policies.save(MerchantIdentity.require(request).tenantId(), input));
    }

    /** 对构建失败（{@code failed}）的政策草稿重新触发索引构建。 */
    @PostMapping("/draft/{id}/retry")
    ResponseEntity<ShopAssistantPolicies.State> rebuild(HttpServletRequest request, @PathVariable String id) {
        return noStore(policies.retry(MerchantIdentity.require(request).tenantId(), id));
    }

    /** 使用虚拟示例订单对索引已就绪（{@code ready}）的草稿发起试聊，验证通过后打上可发布标记 {@code previewed = true}。 */
    @PostMapping("/draft/{id}/preview")
    ResponseEntity<ShopAssistantPolicies.Preview> preview(HttpServletRequest request, @PathVariable String id,
                                                           @RequestBody Question input) {
        return noStore(policies.preview(MerchantIdentity.require(request).tenantId(), id, input.message()));
    }

    /** 将已完成索引构建且通过试聊验证的草稿切换为店铺线上生效政策版本，并记录发布人。 */
    @PostMapping("/draft/{id}/publish")
    ResponseEntity<ShopAssistantPolicies.State> publish(HttpServletRequest request, @PathVariable String id) {
        return noStore(policies.publish(MerchantIdentity.require(request), id));
    }

    /** 开启或关闭本店铺智能客服。未发布店铺政策时使用平台默认客服。 */
    @PutMapping("/enabled")
    ResponseEntity<ShopAssistantPolicies.State> enable(HttpServletRequest request, @Valid @RequestBody Enabled input) {
        return noStore(policies.enable(MerchantIdentity.require(request).tenantId(), input.enabled()));
    }

    private static <T> ResponseEntity<T> noStore(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    record Question(String message) {}
    record Enabled(@NotNull Boolean enabled) {}
}
