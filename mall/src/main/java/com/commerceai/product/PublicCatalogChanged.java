package com.commerceai.product;

/** 公开商品目录变更领域事件（携带 {@code shopId}），用于在事务提交后驱动 {@link PublicCatalogCache} 失效对应店铺缓存。 */
public record PublicCatalogChanged(String shopId) {}
