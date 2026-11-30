package com.commerceai.product;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 商品批量上下架请求与逐项执行结果模型（单次最多 50 件）。
 * 每件商品携带各自乐观锁版本（{@code version}），返回状态涵盖 {@code saved}、{@code skipped}、{@code conflict}、{@code missing} 与 {@code failed}。
 */
final class ProductPublicationBatch {
    private ProductPublicationBatch() {}

    record Request(
            @NotNull(message = "请选择上架状态") Boolean published,
            Boolean onlyOutOfStock,
            @NotNull(message = "请选择商品") @Size(min = 1, max = 50, message = "一次可处理 1 到 50 件商品")
            List<@NotNull @Valid Item> items) {}

    record Item(
            @NotBlank(message = "缺少商品 ID") @Size(max = 36, message = "商品 ID 格式无效") String id,
            @NotBlank(message = "缺少商品版本") @Size(max = 40, message = "商品版本格式无效") String version) {}

    record Result(List<Outcome> items) {}

    record Outcome(String id, String state) {}
}
