package com.commerceai.product;

import java.time.Instant;

public record PublicCatalogProduct(String id, String name, int priceCents, int stock, boolean published,
                                   String imageUrl, String description, Instant updatedAt, int maxPriceCents) {}
