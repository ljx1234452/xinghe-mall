package com.commerceai.order;

import com.commerceai.security.MerchantIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
public class AfterSalesController {
    private final AfterSalesService service;

    public AfterSalesController(AfterSalesService service) { this.service = service; }

    @GetMapping("/api/customer/orders/{number}/after-sales")
    ResponseEntity<List<AfterSalesService.Ticket>> customerTickets(Principal principal, @PathVariable String number) {
        return noStore(service.customerTickets(principal.getName(), number));
    }

    @PostMapping("/api/customer/orders/{number}/after-sales")
    ResponseEntity<AfterSalesService.Ticket> create(Principal principal, @PathVariable String number, @RequestBody AfterSalesService.Application input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(principal.getName(), number, input));
    }

    @GetMapping("/api/merchant/after-sales")
    ResponseEntity<List<AfterSalesService.Ticket>> merchantTickets(HttpServletRequest request) {
        return noStore(service.merchantTickets(MerchantIdentity.require(request).tenantId()));
    }

    @GetMapping("/api/merchant/after-sales/{id}")
    ResponseEntity<AfterSalesService.Ticket> merchantTicket(HttpServletRequest request, @PathVariable String id) {
        return noStore(service.merchantTicket(MerchantIdentity.require(request).tenantId(), id));
    }

    @PostMapping("/api/merchant/after-sales/{id}")
    ResponseEntity<AfterSalesService.Ticket> handle(HttpServletRequest request, @PathVariable String id, @RequestBody AfterSalesService.Handling input) {
        return noStore(service.update(MerchantIdentity.require(request).tenantId(), id, input));
    }

    private static <T> ResponseEntity<T> noStore(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
