package com.commerceai.product;

import com.commerceai.security.MerchantIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/merchant/products")
public class MerchantProductQueryController {
    private final MerchantProductQueryService products;

    public MerchantProductQueryController(MerchantProductQueryService products) {
        this.products = products;
    }

    @GetMapping("/page")
    public ResponseEntity<MerchantProductQueryService.ProductPage> page(HttpServletRequest request,
            @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "all") String status,
            @RequestParam(defaultValue = "all") String stock, @RequestParam(defaultValue = "updatedDesc") String sort,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) Integer minPriceCents, @RequestParam(required = false) Integer maxPriceCents) {
        return privateOk().body(products.page(tenant(request), q, status, stock, sort, page, pageSize,
                minPriceCents, maxPriceCents));
    }

    @GetMapping("/{id}")
    public ResponseEntity<MerchantProductQueryService.Detail> detail(HttpServletRequest request, @PathVariable String id) {
        return privateOk().body(products.detail(tenant(request), id));
    }

    @GetMapping(value = "/{id}/cover", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> cover(HttpServletRequest request, @PathVariable String id) {
        return privateOk().contentType(MediaType.IMAGE_PNG).body(products.thumbnail(tenant(request), id));
    }

    @GetMapping("/out-of-stock")
    public ResponseEntity<List<MerchantProductQueryService.OutOfStockItem>> outOfStock(HttpServletRequest request) {
        return privateOk().body(products.outOfStock(tenant(request)));
    }

    private static String tenant(HttpServletRequest request) {
        return MerchantIdentity.require(request).tenantId();
    }

    private static ResponseEntity.BodyBuilder privateOk() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate());
    }
}
