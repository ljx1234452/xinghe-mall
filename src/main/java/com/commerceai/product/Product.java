package com.commerceai.product;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.apache.ibatis.annotations.AutomapConstructor;

import java.time.Instant;
import java.util.List;

public record Product(String id, String name, int priceCents, int stock, boolean published,
                      String imageUrl, String description, Instant updatedAt,
                      @JsonInclude(JsonInclude.Include.NON_NULL) List<ProductVariant> variants) {
    @AutomapConstructor
    public Product(String id, String name, int priceCents, int stock, boolean published,
                   String imageUrl, String description, Instant updatedAt) {
        this(id, name, priceCents, stock, published, imageUrl, description, updatedAt, null);
    }
}
