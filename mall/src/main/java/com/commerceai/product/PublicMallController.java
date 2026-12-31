package com.commerceai.product;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端公开只读商城首页、店铺目录与全站商品搜索 REST 控制器（{@code /api/mall/**}）。
 * 所有接口均为匿名只读 {@code GET}，不注入 {@code HttpSession} 或 {@code CsrfToken}。
 */
@RestController
@RequestMapping("/api/mall")
public class PublicMallController {
    private final PublicMallService mall;

    PublicMallController(PublicMallService mall) {
        this.mall = mall;
    }

    @GetMapping("/home")
    public PublicMallService.MallHome home(
            @RequestParam(defaultValue = "6") int shopLimit,
            @RequestParam(defaultValue = "12") int productLimit) {
        return mall.home(shopLimit, productLimit);
    }

    @GetMapping("/shops")
    public PublicMallService.ShopPage shops(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "false") boolean hasProducts,
            @RequestParam(defaultValue = "default") String sort,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "12") int pageSize) {
        return mall.shops(q, hasProducts, sort, page, pageSize);
    }

    @GetMapping("/products/search")
    public PublicMallService.ProductSearchPage searchProducts(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) String shopId,
            @RequestParam(defaultValue = "false") boolean inStock,
            @RequestParam(required = false) Integer minPriceCents,
            @RequestParam(required = false) Integer maxPriceCents,
            @RequestParam(defaultValue = "updatedDesc") String sort,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return mall.searchProducts(q, shopId, inStock, minPriceCents, maxPriceCents, sort, page, pageSize);
    }
}
