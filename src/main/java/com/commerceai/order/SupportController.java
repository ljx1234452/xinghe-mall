package com.commerceai.order;

import com.commerceai.security.MerchantIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
public class SupportController {
    private final SupportService support;

    public SupportController(SupportService support) { this.support = support; }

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
    private static <T> ResponseEntity<T> noStore(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
    record Position(long lastMessageId) {}
    record Unread(long unread) {}
}
