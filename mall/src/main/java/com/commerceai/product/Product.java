package com.commerceai.product;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.apache.ibatis.annotations.AutomapConstructor;

import java.time.Instant;
import java.util.List;

/**
 * 商品聚合根视图模型（兼容单款商品与多规格款式商品）。
 * 金额统一以“分”（{@code priceCents}）存储；当存在多款式（{@code variants} 非空）时，
 * 顶层 {@code priceCents} 为各款式最低价，{@code stock} 为各款式库存之和；公开商城详情不暴露内部 {@code productNo}。
 */
public record Product(String id, String name, int priceCents, int stock, boolean published,
                      String imageUrl, String description, Instant updatedAt,
                      @JsonInclude(JsonInclude.Include.NON_NULL) List<ProductVariant> variants,
                      @JsonInclude(JsonInclude.Include.NON_NULL) Long productNo) {
    @AutomapConstructor
    public Product(String id, String name, int priceCents, int stock, boolean published,
                   String imageUrl, String description, Instant updatedAt, Long productNo) {
        this(id, name, priceCents, stock, published, imageUrl, description, updatedAt, null, productNo);
    }

    Product withProductNo(long number) {
        return new Product(id, name, priceCents, stock, published, imageUrl, description, updatedAt, variants, number);
    }
}
