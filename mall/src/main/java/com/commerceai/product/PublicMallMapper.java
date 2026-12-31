package com.commerceai.product;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * C 端公开商城首页、营业店铺分页列表、全站商品检索及公开封面两阶段查询 MyBatis Mapper。
 * <p>
 * 安全与性能约束：
 * - 所有跨店查询均硬绑定 {@code JOIN platform_shop s ON s.id = p.tenant_id WHERE s.enabled = TRUE AND p.published = TRUE}；
 * - 列表与元数据查询不读取 {@code MEDIUMTEXT image_url}，仅返回 {@code OCTET_LENGTH(p.image_url) > 0}；
 * - 排序键与 Flyway {@code V3__public_mall_search_indexes.sql} 中显式降序索引保持一致，避免 {@code Using filesort}；
 * - 不暴露 {@code product_no}、停业原因、商家账号或未上架草稿。
 */
@Mapper
public interface PublicMallMapper {
    String SEARCH_BASE = """
            FROM product p
            JOIN platform_shop s ON s.id = p.tenant_id
            WHERE s.enabled = TRUE AND p.published = TRUE
            <if test="filter.shopId != null">AND s.id = #{filter.shopId}</if>
            <if test="filter.keywordPattern != null">
                AND (REGEXP_LIKE(p.name, #{filter.keywordPattern}, 'c')
                     OR REGEXP_LIKE(s.name, #{filter.keywordPattern}, 'c'))
            </if>
            <if test="filter.inStock">AND p.stock > 0</if>
            <if test="filter.minPriceCents != null or filter.maxPriceCents != null">
                AND (
                    EXISTS (SELECT 1 FROM product_variant v WHERE v.product_id = p.id
                        <if test="filter.minPriceCents != null">AND v.price_cents &gt;= #{filter.minPriceCents}</if>
                        <if test="filter.maxPriceCents != null">AND v.price_cents &lt;= #{filter.maxPriceCents}</if>
                    )
                    OR (
                        NOT EXISTS (SELECT 1 FROM product_variant v WHERE v.product_id = p.id)
                        <if test="filter.minPriceCents != null">AND p.price_cents &gt;= #{filter.minPriceCents}</if>
                        <if test="filter.maxPriceCents != null">AND p.price_cents &lt;= #{filter.maxPriceCents}</if>
                    )
                )
            </if>
            """;

    @Select("SELECT COUNT(*) FROM platform_shop s WHERE s.enabled = TRUE")
    long countEnabledShops();

    @Select("""
            SELECT COUNT(*)
            FROM product p
            JOIN platform_shop s ON s.id = p.tenant_id
            WHERE s.enabled = TRUE AND p.published = TRUE
            """)
    long countPublishedProducts();

    @Select("""
            SELECT s.id, s.name,
                   COUNT(p.id) AS product_count,
                   COUNT(CASE WHEN p.stock > 0 THEN 1 END) AS in_stock_product_count
            FROM platform_shop s
            LEFT JOIN product p ON p.tenant_id = s.id AND p.published = TRUE
            WHERE s.enabled = TRUE
            GROUP BY s.id, s.name, s.created_at
            ORDER BY product_count DESC, s.created_at DESC, s.id ASC
            LIMIT #{limit}
            """)
    List<ShopCardRow> findFeaturedShops(@Param("limit") int limit);

    @Select("""
            SELECT p.id, s.id AS shop_id, s.name AS shop_name, p.name, p.price_cents,
                   COALESCE((SELECT MAX(v.price_cents) FROM product_variant v WHERE v.product_id = p.id), p.price_cents)
                       AS max_price_cents,
                   p.stock, OCTET_LENGTH(p.image_url) > 0 AS has_cover, p.updated_at
            FROM product p
            JOIN platform_shop s ON s.id = p.tenant_id
            WHERE s.enabled = TRUE AND p.published = TRUE
            ORDER BY p.updated_at DESC, p.id ASC
            LIMIT #{limit}
            """)
    List<ProductRow> findLatestProducts(@Param("limit") int limit);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM platform_shop s
            WHERE s.enabled = TRUE
            <if test="namePattern != null">AND REGEXP_LIKE(s.name, #{namePattern}, 'c')</if>
            <if test="hasProducts">
                AND EXISTS (SELECT 1 FROM product p WHERE p.tenant_id = s.id AND p.published = TRUE)
            </if>
            </script>
            """)
    long countShops(@Param("namePattern") String namePattern, @Param("hasProducts") boolean hasProducts);

    @Select("""
            <script>
            SELECT s.id, s.name,
                   (SELECT COUNT(*) FROM product p WHERE p.tenant_id = s.id AND p.published = TRUE) AS product_count,
                   (SELECT COUNT(*) FROM product p WHERE p.tenant_id = s.id AND p.published = TRUE AND p.stock > 0)
                       AS in_stock_product_count
            FROM platform_shop s
            WHERE s.enabled = TRUE
            <if test="namePattern != null">AND REGEXP_LIKE(s.name, #{namePattern}, 'c')</if>
            <if test="hasProducts">
                AND EXISTS (SELECT 1 FROM product p WHERE p.tenant_id = s.id AND p.published = TRUE)
            </if>
            ORDER BY
            <choose>
                <when test="sort == 'newest'">s.created_at DESC, s.id ASC</when>
                <when test="sort == 'nameAsc'">s.name COLLATE utf8mb4_zh_0900_as_cs ASC, s.id ASC</when>
                <otherwise>product_count DESC, s.created_at DESC, s.id ASC</otherwise>
            </choose>
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<ShopCardRow> findShops(@Param("namePattern") String namePattern, @Param("hasProducts") boolean hasProducts,
                                @Param("sort") String sort, @Param("pageSize") int pageSize, @Param("offset") long offset);

    @Select("""
            <script>
            SELECT shop_id, product_id, updated_at
            FROM (
                SELECT p.tenant_id AS shop_id, p.id AS product_id, p.updated_at,
                       ROW_NUMBER() OVER (PARTITION BY p.tenant_id ORDER BY p.updated_at DESC, p.id ASC) AS rn
                FROM product p
                JOIN platform_shop s ON s.id = p.tenant_id
                WHERE s.enabled = TRUE AND p.published = TRUE
                  AND OCTET_LENGTH(p.image_url) > 0
                  AND p.tenant_id IN
                  <foreach item="shopId" collection="shopIds" open="(" separator="," close=")">
                      #{shopId}
                  </foreach>
            ) ranked
            WHERE rn &lt;= 3
            ORDER BY shop_id ASC, rn ASC
            </script>
            """)
    List<ShopPreviewCoverRow> findShopPreviewCovers(@Param("shopIds") List<String> shopIds);

    @Select("<script>SELECT COUNT(*) " + SEARCH_BASE + "</script>")
    long countSearchProducts(@Param("filter") ProductSearchFilter filter);

    @Select("""
            <script>
            SELECT p.id, s.id AS shop_id, s.name AS shop_name, p.name, p.price_cents,
                   COALESCE((SELECT MAX(v.price_cents) FROM product_variant v WHERE v.product_id = p.id), p.price_cents)
                       AS max_price_cents,
                   p.stock, OCTET_LENGTH(p.image_url) > 0 AS has_cover, p.updated_at
            """ + SEARCH_BASE + """
            ORDER BY
            <choose>
                <when test="sort == 'priceAsc'">p.price_cents ASC, p.id ASC</when>
                <when test="sort == 'priceDesc'">max_price_cents DESC, p.id ASC</when>
                <otherwise>p.updated_at DESC, p.id ASC</otherwise>
            </choose>
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<ProductRow> searchProducts(@Param("filter") ProductSearchFilter filter, @Param("sort") String sort,
                                    @Param("pageSize") int pageSize, @Param("offset") long offset);

    /** 阶段一轻量原子联表元数据查询：不读 {@code MEDIUMTEXT image_url}，同时校验店铺营业与商品已上架。 */
    @Select("""
            SELECT p.updated_at, OCTET_LENGTH(p.image_url) > 0 AS has_image
            FROM product p
            JOIN platform_shop s ON s.id = p.tenant_id
            WHERE s.id = #{shopId} AND s.enabled = TRUE AND p.id = #{id} AND p.published = TRUE
            """)
    Optional<CoverMeta> findPublicCoverMeta(@Param("shopId") String shopId, @Param("id") String id);

    /** 阶段二按主键回源读取原图字段（同样强制绑定营业店铺与已上架状态）。 */
    @Select("""
            SELECT p.image_url
            FROM product p
            JOIN platform_shop s ON s.id = p.tenant_id
            WHERE s.id = #{shopId} AND s.enabled = TRUE AND p.id = #{id} AND p.published = TRUE
            """)
    Optional<String> findPublicCoverImage(@Param("shopId") String shopId, @Param("id") String id);

    record ProductSearchFilter(String keywordPattern, String shopId, boolean inStock,
                               Integer minPriceCents, Integer maxPriceCents) {}

    record ShopCardRow(String id, String name, long productCount, long inStockProductCount) {}

    record ShopPreviewCoverRow(String shopId, String productId, Instant updatedAt) {}

    record ProductRow(String id, String shopId, String shopName, String name, int priceCents, int maxPriceCents,
                      int stock, boolean hasCover, Instant updatedAt) {}

    record CoverMeta(Instant updatedAt, boolean hasImage) {}
}
