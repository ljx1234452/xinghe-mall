package com.commerceai.order;

import com.commerceai.security.MerchantIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
public class OrderController {
    private final CustomerAccounts accounts;
    private final CustomerAddressBook addresses;
    private final OrderService orders;

    public OrderController(CustomerAccounts accounts, OrderService orders, CustomerAddressBook addresses) {
        this.accounts = accounts;
        this.orders = orders;
        this.addresses = addresses;
    }

    @GetMapping("/api/customer/csrf")
    public ResponseEntity<Token> csrf(CsrfToken csrf) {
        return noStore(new Token(csrf.getHeaderName(), csrf.getParameterName(), csrf.getToken()));
    }

    @PostMapping("/api/customer/register")
    public ResponseEntity<Void> register(@RequestBody Registration form) {
        accounts.register(form.username(), form.nickname(), form.password());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/api/customer/session")
    public ResponseEntity<CustomerSession> customerSession(Principal principal, CsrfToken csrf) {
        return noStore(new CustomerSession(accounts.nickname(principal.getName()),
                csrf.getHeaderName(), csrf.getParameterName(), csrf.getToken()));
    }

    @GetMapping("/api/customer/addresses")
    public ResponseEntity<List<CustomerAddressBook.Entry>> addressBook(Principal principal) {
        return noStore(addresses.list(principal.getName()));
    }

    @PostMapping("/api/customer/addresses")
    public ResponseEntity<CustomerAddressBook.Entry> createAddress(Principal principal, @RequestBody DeliveryAddress input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(addresses.create(principal.getName(), input));
    }

    @PutMapping("/api/customer/addresses/{id}")
    public ResponseEntity<CustomerAddressBook.Entry> updateAddress(Principal principal, @PathVariable String id,
                                                                   @RequestBody DeliveryAddress input) {
        return noStore(addresses.update(principal.getName(), id, input));
    }

    @DeleteMapping("/api/customer/addresses/{id}")
    public ResponseEntity<Void> deleteAddress(Principal principal, @PathVariable String id) {
        addresses.delete(principal.getName(), id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/api/customer/orders")
    public ResponseEntity<List<OrderService.Order>> customerOrders(Principal principal) {
        return noStore(orders.customerOrders(principal.getName()));
    }

    @PostMapping("/api/customer/orders")
    public ResponseEntity<OrderService.Order> place(Principal principal, @RequestBody OrderService.Place request) {
        return noStore(orders.place(principal.getName(), request));
    }

    @GetMapping("/api/customer/orders/{number}")
    public ResponseEntity<OrderService.Order> customerOrder(Principal principal, @PathVariable String number) {
        return noStore(orders.forCustomer(principal.getName(), number));
    }

    @PostMapping("/api/customer/orders/{number}/cancel")
    public ResponseEntity<OrderService.Order> cancel(Principal principal, @PathVariable String number,
                                                     @RequestBody(required = false) CancelRequest request) {
        return noStore(orders.requestCancellation(principal.getName(), number, request == null ? null : request.reason()));
    }

    @PostMapping("/api/customer/orders/{number}/receive")
    public ResponseEntity<OrderService.Order> receive(Principal principal, @PathVariable String number) {
        return noStore(orders.receive(principal.getName(), number));
    }

    @GetMapping("/api/merchant/orders")
    public ResponseEntity<List<OrderService.Order>> merchantOrders(HttpServletRequest request) {
        return noStore(orders.merchantOrders(MerchantIdentity.require(request).tenantId()));
    }

    @GetMapping("/api/merchant/orders/{number}")
    public ResponseEntity<OrderService.Order> merchantOrder(HttpServletRequest request, @PathVariable String number) {
        return noStore(orders.forMerchant(MerchantIdentity.require(request).tenantId(), number));
    }

    @PostMapping("/api/merchant/orders/{number}/ship")
    public ResponseEntity<OrderService.Order> ship(HttpServletRequest request, @PathVariable String number,
                                                  @RequestBody OrderService.Shipping shipping) {
        return noStore(orders.ship(MerchantIdentity.require(request).tenantId(), number, shipping));
    }

    @PostMapping("/api/merchant/orders/{number}/cancel")
    public ResponseEntity<OrderService.Order> cancelForMerchant(HttpServletRequest request, @PathVariable String number,
                                                                @RequestBody(required = false) CancelRequest cancellation) {
        return noStore(orders.cancelForMerchant(MerchantIdentity.require(request).tenantId(), number,
                cancellation == null ? null : cancellation.reason()));
    }

    @PostMapping("/api/merchant/orders/{number}/cancel-request")
    public ResponseEntity<OrderService.Order> reviewCancellation(HttpServletRequest request, @PathVariable String number,
                                                                 @RequestBody OrderService.CancelReview decision) {
        return noStore(orders.reviewCancellation(MerchantIdentity.require(request).tenantId(), number, decision));
    }

    private static <T> ResponseEntity<T> noStore(T payload) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payload);
    }

    record Token(String csrfHeader, String csrfParameter, String csrfToken) {}
    record CancelRequest(String reason) {
        @Override public String toString() { return "CancelRequest[protected]"; }
    }
    record CustomerSession(String nickname, String csrfHeader, String csrfParameter, String csrfToken) {}
    record Registration(String username, String nickname, String password) {
        @Override public String toString() { return "Registration[protected]"; }
    }
}
