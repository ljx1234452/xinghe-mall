package com.commerceai.product;

import com.commerceai.platform.PlatformService;
import com.commerceai.platform.PlatformService.PublicShop;
import com.commerceai.security.MerchantIdentity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class ProductController {
    private static final String PRODUCT_VERSION = "X-Product-Version";
    private final ProductService products;
    private final PlatformService platform;

    public ProductController(ProductService products, PlatformService platform) {
        this.products = products;
        this.platform = platform;
    }

    @PostMapping("/api/merchant/products")
    @ResponseStatus(HttpStatus.CREATED)
    public Product create(HttpServletRequest http, @Valid @RequestBody CreateProductRequest request) {
        return products.create(tenant(http), request);
    }

    @GetMapping("/api/merchant/products")
    public List<Product> merchantProducts(HttpServletRequest http) {
        return products.listForMerchant(tenant(http));
    }

    @PutMapping("/api/merchant/products/{id}")
    public Product update(HttpServletRequest http, @PathVariable String id,
                          @RequestHeader(name = PRODUCT_VERSION, required = false) String version,
                          @Valid @RequestBody CreateProductRequest request) {
        String tenantId = tenant(http);
        return version == null ? products.update(tenantId, id, request) : products.update(tenantId, id, request, version);
    }

    @PutMapping("/api/merchant/products/{id}/publication")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setPublished(HttpServletRequest http, @PathVariable String id,
                             @RequestHeader(name = PRODUCT_VERSION, required = false) String version,
                             @Valid @RequestBody PublicationRequest request) {
        String tenantId = tenant(http);
        if (version == null) products.setPublished(tenantId, id, request.published());
        else products.setPublished(tenantId, id, request.published(), version);
    }

    @PostMapping("/api/merchant/products/publication/batch")
    public ProductPublicationBatch.Result setPublishedBatch(HttpServletRequest http,
                                                            @Valid @RequestBody ProductPublicationBatch.Request request) {
        return products.setPublishedBatch(tenant(http), request);
    }

    @GetMapping("/api/shops")
    public List<PublicShop> shops() {
        return platform.publicShops();
    }

    @GetMapping("/api/shops/{shopId}/products")
    @Transactional(readOnly = true)
    public ShopCatalog shopProducts(@PathVariable String shopId) {
        PublicShop shop = platform.requirePublicShop(shopId);
        return new ShopCatalog(shop.name(), products.listForShop(shop.id()));
    }

    @GetMapping("/api/shops/{shopId}/products/{id}")
    @Transactional(readOnly = true)
    public Product shopProduct(@PathVariable String shopId, @PathVariable String id) {
        return products.getForShop(platform.requirePublicShop(shopId).id(), id);
    }

    private static String tenant(HttpServletRequest http) {
        return MerchantIdentity.require(http).tenantId();
    }

    public record ShopCatalog(String shopName, List<PublicCatalogProduct> products) {}

    public record PublicationRequest(@NotNull(message = "请选择上架状态") Boolean published) {}
}
