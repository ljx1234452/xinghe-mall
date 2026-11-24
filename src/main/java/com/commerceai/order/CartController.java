package com.commerceai.order;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/customer/cart")
public class CartController {
    private final CartService cart;
    private final OrderService orders;

    public CartController(CartService cart, OrderService orders) {
        this.cart = cart;
        this.orders = orders;
    }

    @GetMapping
    ResponseEntity<List<CartService.Row>> list(Principal principal) { return result(cart.list(principal.getName())); }

    @PostMapping("/items")
    ResponseEntity<CartService.Row> add(Principal principal, @RequestBody CartService.Add input) {
        return result(cart.add(principal.getName(), input));
    }

    @PutMapping("/items/{id}")
    ResponseEntity<CartService.Row> update(Principal principal, @PathVariable String id, @RequestBody Quantity input) {
        return result(cart.update(principal.getName(), id, input.quantity()));
    }

    @DeleteMapping("/items/{id}")
    ResponseEntity<Void> remove(Principal principal, @PathVariable String id) {
        cart.remove(principal.getName(), id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/checkout")
    ResponseEntity<OrderService.Order> checkout(Principal principal, @RequestBody OrderService.CartCheckout input) {
        return result(orders.placeFromCart(principal.getName(), input));
    }

    private static <T> ResponseEntity<T> result(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    record Quantity(int quantity) {}
}
