package com.commerceai.order;

import com.commerceai.security.MerchantIdentity;
import com.commerceai.security.SupportStreamAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.security.Principal;
import java.util.List;
import java.util.Optional;

/**
 * 顾客与商家双端店铺人工客服 HTTP/SSE 控制器。
 *
 * <p>职责与隔离机制：
 * <ul>
 *   <li>顾客端（{@code /api/customer/support/...}）与商家端（{@code /api/merchant/support/...}）统一映射为 {@link SupportService.Viewer}，分别按 {@code customer_id} 与 {@code shop_id} 隔离会话可见性、未读游标与软删除水位线。</li>
 *   <li>SSE 实时变更流（{@code /events}）：当启用 {@code redis-session} 时建立长连接并绑定 {@link SupportStreamAccess} 会话有效性探针；未启用 Redis 时返回 {@code 204 No Content} 由前端自动退化为轮询。</li>
 * </ul>
 */
@RestController
public class SupportController {
    private final SupportService support;
    private final Optional<SupportNotifications> notifications;
    private final Optional<SupportStreamAccess> streamAccess;

    public SupportController(SupportService support, Optional<SupportNotifications> notifications,
                             Optional<SupportStreamAccess> streamAccess) {
        this.support = support;
        this.notifications = notifications;
        this.streamAccess = streamAccess;
    }

    /** 顾客端人工客服实时刷新通知 SSE 流（未启用 Redis Pub/Sub 时优雅返回 204）。 */
    @GetMapping(value = "/api/customer/support/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> customerEvents(Principal principal, HttpServletRequest request) {
        var audience = customer(principal);
        return notifications.map(service -> stream(service.open(audience,
                        streamAccess.orElseThrow().customer(request, audience.owner()))))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    /** 商家端人工客服实时刷新通知 SSE 流（持续核验商家登录态与租户归属，失效时立即断开流）。 */
    @GetMapping(value = "/api/merchant/support/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> merchantEvents(HttpServletRequest request) {
        var identity = MerchantIdentity.require(request);
        return notifications.map(service -> stream(service.open(new SupportService.Viewer(true, identity.tenantId()),
                        streamAccess.orElseThrow().merchant(request, identity))))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    @GetMapping("/api/customer/support")
    ResponseEntity<List<SupportService.ThreadView>> customerList(Principal principal) { return noStore(support.list(customer(principal))); }

    @GetMapping("/api/customer/support/unread")
    ResponseEntity<Unread> customerUnread(Principal principal) { return noStore(new Unread(support.customerUnread(principal.getName()))); }

    @GetMapping("/api/customer/support/{id}/messages")
    ResponseEntity<SupportService.Page> customerHistory(Principal principal, @PathVariable String id,
    @RequestParam(required = false) Long before, @RequestParam(required = false) Long after) {
        return noStore(support.history(customer(principal), id, before, after));
    }

    /** 顾客向店铺人工客服发送消息（可复用当前活跃会话或显式开启新会话，支持附带商品/订单/售后工单引用）。 */
    @PostMapping("/api/customer/support/send")
    ResponseEntity<SupportService.Sent> customerSend(Principal principal, @RequestBody SupportService.CustomerSend input) {
        return noStore(support.customerSend(principal.getName(), input));
    }

    @PostMapping("/api/customer/support/{id}/read")
    ResponseEntity<SupportService.ThreadView> customerRead(Principal principal, @PathVariable String id, @RequestBody Position input) {
        return noStore(support.markRead(customer(principal), id, input.lastMessageId()));
    }

    /** 顾客单侧软删除会话（必须传入前端已知的 {@code lastMessageId}，若期间到达新消息则拒绝删除以防漏看）。 */
    @DeleteMapping("/api/customer/support/{id}")
    ResponseEntity<Void> customerDelete(Principal principal, @PathVariable String id, @RequestParam long lastMessageId) {
        return delete(customer(principal), id, lastMessageId);
    }

    @GetMapping("/api/merchant/support")
    ResponseEntity<List<SupportService.ThreadView>> merchantList(HttpServletRequest request) { return noStore(support.list(merchant(request))); }

    /** 查询允许当前商家主动发起联系的顾客名单（仅限在本店下过单或已有咨询记录的顾客）。 */
    @GetMapping("/api/merchant/support/recipients")
    ResponseEntity<List<SupportService.Recipient>> recipients(HttpServletRequest request) {
        return noStore(support.recipients(merchant(request).owner()));
    }

    /** 商家主动向有业务关联的顾客新建咨询会话并发送首条消息。 */
    @PostMapping("/api/merchant/support/send")
    ResponseEntity<SupportService.Sent> merchantStart(HttpServletRequest request, @RequestBody SupportService.MerchantStart input) {
        return noStore(support.merchantStart(merchant(request).owner(), input));
    }

    @GetMapping("/api/merchant/support/{id}/messages")
    ResponseEntity<SupportService.Page> merchantHistory(HttpServletRequest request, @PathVariable String id,
    @RequestParam(required = false) Long before, @RequestParam(required = false) Long after) {
        return noStore(support.history(merchant(request), id, before, after));
    }

    @PostMapping("/api/merchant/support/{id}/messages")
    ResponseEntity<SupportService.Sent> merchantSend(HttpServletRequest request, @PathVariable String id, @RequestBody SupportService.Send input) {
        return noStore(support.merchantSend(merchant(request).owner(), id, input));
    }

    @PostMapping("/api/merchant/support/{id}/read")
    ResponseEntity<SupportService.ThreadView> merchantRead(HttpServletRequest request, @PathVariable String id, @RequestBody Position input) {
        return noStore(support.markRead(merchant(request), id, input.lastMessageId()));
    }

    /** 商家结束当前咨询会话（核对 {@code lastMessageId} 确保未遗漏顾客刚发出的新消息）。 */
    @PostMapping("/api/merchant/support/{id}/close")
    ResponseEntity<SupportService.ThreadView> merchantClose(HttpServletRequest request, @PathVariable String id, @RequestBody Position input) {
        return noStore(support.close(merchant(request).owner(), id, input.lastMessageId()));
    }

    @DeleteMapping("/api/merchant/support/{id}")
    ResponseEntity<Void> merchantDelete(HttpServletRequest request, @PathVariable String id, @RequestParam long lastMessageId) {
        return delete(merchant(request), id, lastMessageId);
    }

    private ResponseEntity<Void> delete(SupportService.Viewer viewer, String id, long lastMessageId) {
        support.delete(viewer, id, lastMessageId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static SupportService.Viewer customer(Principal principal) { return new SupportService.Viewer(false, principal.getName()); }
    private static SupportService.Viewer merchant(HttpServletRequest request) { return new SupportService.Viewer(true, MerchantIdentity.require(request).tenantId()); }
    private static ResponseEntity<SseEmitter> stream(SseEmitter emitter) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_EVENT_STREAM).header("X-Accel-Buffering", "no").body(emitter);
    }
    private static <T> ResponseEntity<T> noStore(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
    record Position(long lastMessageId) {}
    record Unread(long unread) {}
}
