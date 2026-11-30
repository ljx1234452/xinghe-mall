package com.commerceai.order;

import com.commerceai.security.MerchantIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

/**
 * 售后工单 HTTP 接口控制器，按身份域严格隔离顾客端与商家端路由：
 * 顾客端从认证 {@link Principal} 提取 {@code customerId}，商家端通过 {@link MerchantIdentity} 提取租户 {@code shopId}，
 * 所有响应均禁用浏览器与代理缓存（{@code no-store}），确保工单状态流转实时可见。
 */
@RestController
public class AfterSalesController {
    private final AfterSalesService service;

    public AfterSalesController(AfterSalesService service) { this.service = service; }

    /** 查询顾客指定订单下的全部售后工单列表。 */
    @GetMapping("/api/customer/orders/{number}/after-sales")
    ResponseEntity<List<AfterSalesService.Ticket>> customerTickets(Principal principal, @PathVariable String number) {
        return noStore(service.customerTickets(principal.getName(), number));
    }

    /** 顾客针对已发货或已完成订单中的单条商品明细发起售后/退款申请。 */
    @PostMapping("/api/customer/orders/{number}/after-sales")
    ResponseEntity<AfterSalesService.Ticket> create(Principal principal, @PathVariable String number, @RequestBody AfterSalesService.Application input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(principal.getName(), number, input));
    }

    /** 查询当前商家租户名下的全部售后工单。 */
    @GetMapping("/api/merchant/after-sales")
    ResponseEntity<List<AfterSalesService.Ticket>> merchantTickets(HttpServletRequest request) {
        return noStore(service.merchantTickets(MerchantIdentity.require(request).tenantId()));
    }

    /** 查询当前商家租户下的单张售后工单详情。 */
    @GetMapping("/api/merchant/after-sales/{id}")
    ResponseEntity<AfterSalesService.Ticket> merchantTicket(HttpServletRequest request, @PathVariable String id) {
        return noStore(service.merchantTicket(MerchantIdentity.require(request).tenantId(), id));
    }

    /** 商家受理、驳回或办结售后工单。 */
    @PostMapping("/api/merchant/after-sales/{id}")
    ResponseEntity<AfterSalesService.Ticket> handle(HttpServletRequest request, @PathVariable String id, @RequestBody AfterSalesService.Handling input) {
        return noStore(service.update(MerchantIdentity.require(request).tenantId(), id, input));
    }

    private static <T> ResponseEntity<T> noStore(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
