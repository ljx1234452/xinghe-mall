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

    @GetMapping(value = "/api/customer/support/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> customerEvents(Principal principal, HttpServletRequest request) {
        var audience = customer(principal);
        return notifications.map(service -> stream(service.open(audience,
                        streamAccess.orElseThrow().customer(request, audience.owner()))))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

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

    @PostMapping("/api/customer/support/send")
    ResponseEntity<SupportService.Sent> customerSend(Principal principal, @RequestBody SupportService.CustomerSend input) {
        return noStore(support.customerSend(principal.getName(), input));
    }

    @PostMapping("/api/customer/support/{id}/read")
    ResponseEntity<SupportService.ThreadView> customerRead(Principal principal, @PathVariable String id, @RequestBody Position input) {
        return noStore(support.markRead(customer(principal), id, input.lastMessageId()));
    }

    @GetMapping("/api/merchant/support")
    ResponseEntity<List<SupportService.ThreadView>> merchantList(HttpServletRequest request) { return noStore(support.list(merchant(request))); }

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

    @PostMapping("/api/merchant/support/{id}/close")
    ResponseEntity<SupportService.ThreadView> merchantClose(HttpServletRequest request, @PathVariable String id, @RequestBody Position input) {
        return noStore(support.close(merchant(request).owner(), id, input.lastMessageId()));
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
