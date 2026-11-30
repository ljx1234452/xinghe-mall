package com.commerceai.order;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

/**
 * 顾客购物车与购物车合并结算 HTTP 控制器（{@code /api/customer/cart}）。
 *
 * <p>所有接口绑定当前登录顾客 {@link Principal} 实现账户隔离，其中结算接口委托 {@link OrderService#placeFromCart}
 * 在同一事务内完成库存扣减、价格核验与已选购物车条目清理。
 */
@RestController
@RequestMapping("/api/customer/cart")
public class CartController {
    private final CartService cart;
    private final OrderService orders;

    public CartController(CartService cart, OrderService orders) {
        this.cart = cart;
        this.orders = orders;
    }

    /** 获取当前顾客购物车商品列表及实时库存/上下架可用性状态。 */
    @GetMapping
    ResponseEntity<List<CartService.Row>> list(Principal principal) { return result(cart.list(principal.getName())); }

    /** 加入购物车（支持携带 {@code requestId} 防止网络重试导致数量翻倍累加）。 */
    @PostMapping("/items")
    ResponseEntity<CartService.Row> add(Principal principal, @RequestBody CartService.Add input) {
        return result(cart.add(principal.getName(), input));
    }

    /** 修改购物车指定条目的购买数量（上调数量时校验实时库存与上架状态，下调数量允许保留以便清理超买）。 */
    @PutMapping("/items/{id}")
    ResponseEntity<CartService.Row> update(Principal principal, @PathVariable String id, @RequestBody Quantity input) {
        return result(cart.update(principal.getName(), id, input.quantity()));
    }

    /** 从购物车移除指定商品条目。 */
    @DeleteMapping("/items/{id}")
    ResponseEntity<Void> remove(Principal principal, @PathVariable String id) {
        cart.remove(principal.getName(), id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /** 按单店铺勾选的购物车条目与确认单价提交订单。 */
    @PostMapping("/checkout")
    ResponseEntity<OrderService.Order> checkout(Principal principal, @RequestBody OrderService.CartCheckout input) {
        return result(orders.placeFromCart(principal.getName(), input));
    }

    private static <T> ResponseEntity<T> result(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    record Quantity(int quantity) {}
}
