package com.commerceai.product;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Mapper
public interface ProductMapper {
    String NEXT_VERSION = "GREATEST(CURRENT_TIMESTAMP(6), TIMESTAMPADD(MICROSECOND, 1, updated_at))";
    String UPDATE_FIELDS = """
            UPDATE product
            SET name = #{product.name},
                <choose>
                    <when test="product.variants == null">
                        price_cents = CASE WHEN EXISTS (SELECT 1 FROM product_variant WHERE product_id = #{product.id})
                            THEN price_cents ELSE #{product.priceCents} END,
                        stock = CASE WHEN EXISTS (SELECT 1 FROM product_variant WHERE product_id = #{product.id})
                            THEN stock ELSE #{product.stock} END,
                    </when>
                    <otherwise>
                        price_cents = #{product.priceCents}, stock = #{product.stock},
                    </otherwise>
                </choose>
                published = #{product.published}, image_url = #{product.imageUrl},
                description = #{product.description}, updated_at =
            """ + NEXT_VERSION + " WHERE tenant_id = #{tenantId} AND id = #{product.id}";
    String UPDATE_PUBLICATION = "UPDATE product SET published = #{published}, updated_at = "
            + NEXT_VERSION + " WHERE tenant_id = #{tenantId} AND id = #{id}";

    @Insert("""
            INSERT INTO product (id, tenant_id, name, price_cents, stock, published, image_url, description, updated_at)
            VALUES (#{product.id}, #{tenantId}, #{product.name}, #{product.priceCents},
                    #{product.stock}, #{product.published}, #{product.imageUrl}, #{product.description},
                    #{product.updatedAt})
            """)
    void insert(@Param("tenantId") String tenantId, @Param("product") Product product);

    @Select("""
            SELECT id, name, price_cents, stock, published, image_url, description, updated_at FROM product
            WHERE tenant_id = #{tenantId}
            ORDER BY updated_at DESC, created_at DESC, id DESC
            """)
    List<Product> findByTenant(@Param("tenantId") String tenantId);

    @Select("""
            SELECT p.id, p.name, p.price_cents, p.stock, p.published, p.image_url, p.description, p.updated_at,
                   COALESCE((SELECT MAX(v.price_cents) FROM product_variant v WHERE v.product_id = p.id), p.price_cents)
                       AS max_price_cents
            FROM product p
            WHERE p.tenant_id = #{tenantId} AND p.published = TRUE
            ORDER BY p.updated_at DESC, p.created_at DESC, p.id DESC
            """)
    List<PublicCatalogProduct> findPublishedByTenant(@Param("tenantId") String tenantId);

    @Select("""
            SELECT id, name, price_cents, stock, published, image_url, description, updated_at FROM product
            WHERE tenant_id = #{tenantId} AND id = #{id} AND published = TRUE
            """)
    Optional<Product> findPublishedProduct(@Param("tenantId") String tenantId, @Param("id") String id);

    @Update("<script>" + UPDATE_FIELDS + "</script>")
    int update(@Param("tenantId") String tenantId, @Param("product") Product product);

    @Update("<script>" + UPDATE_FIELDS + " AND updated_at = #{version}</script>")
    int updateIfCurrent(@Param("tenantId") String tenantId, @Param("product") Product product,
                        @Param("version") Instant version);

    @Update(UPDATE_PUBLICATION)
    int updatePublished(@Param("tenantId") String tenantId, @Param("id") String id,
                        @Param("published") boolean published);

    @Update(UPDATE_PUBLICATION + " AND updated_at = #{version}")
    int updatePublishedIfCurrent(@Param("tenantId") String tenantId, @Param("id") String id,
                                 @Param("published") boolean published, @Param("version") Instant version);

    @Update(UPDATE_PUBLICATION + """
             AND published <> #{published} AND updated_at = #{version}
             AND (#{onlyOutOfStock} = FALSE OR stock = 0)
            """)
    int updateBatchPublication(@Param("tenantId") String tenantId, @Param("id") String id,
                               @Param("published") boolean published, @Param("version") Instant version,
                               @Param("onlyOutOfStock") boolean onlyOutOfStock);

    String SELECT_WRITE_STATE = """
            SELECT published, stock, updated_at, price_cents FROM product
            WHERE tenant_id = #{tenantId} AND id = #{id}
            """;

    @Select(SELECT_WRITE_STATE)
    Optional<WriteState> findWriteState(@Param("tenantId") String tenantId, @Param("id") String id);

    @Select(SELECT_WRITE_STATE + " FOR UPDATE")
    Optional<WriteState> lockWriteState(@Param("tenantId") String tenantId, @Param("id") String id);

    @Select("""
            SELECT v.id, v.name, v.price_cents, v.stock, v.image_url
            FROM product_variant v JOIN product p ON p.id = v.product_id
            WHERE p.tenant_id = #{tenantId} AND p.id = #{productId}
            ORDER BY v.position, v.id
            """)
    List<ProductVariant> findVariants(@Param("tenantId") String tenantId, @Param("productId") String productId);

    @Select("""
            SELECT v.id FROM product_variant v JOIN product p ON p.id = v.product_id
            WHERE p.tenant_id = #{tenantId} AND p.id = #{productId}
            FOR UPDATE
            """)
    List<String> findVariantIdsForUpdate(@Param("tenantId") String tenantId, @Param("productId") String productId);

    @Select("""
            SELECT COALESCE(i.variant_id, '') AS variant_id, SUM(i.quantity) AS quantity
            FROM (
                SELECT order_number, product_id, variant_id, quantity FROM mall_order_item WHERE product_id = #{productId}
                UNION ALL
                SELECT order_number, product_id, variant_id, quantity FROM mall_order_line WHERE product_id = #{productId}
            ) i JOIN mall_order o ON o.number = i.order_number
            WHERE i.product_id = #{productId} AND o.shop_id = #{tenantId} AND o.status = 'pending'
            GROUP BY i.variant_id
            """)
    List<PendingQuantity> pendingOrderQuantities(@Param("tenantId") String tenantId, @Param("productId") String productId);

    record PendingQuantity(String variantId, long quantity) {}

    @Delete("""
            DELETE v FROM product_variant v JOIN product p ON p.id = v.product_id
            WHERE p.tenant_id = #{tenantId} AND p.id = #{productId}
            """)
    void deleteVariants(@Param("tenantId") String tenantId, @Param("productId") String productId);

    @Insert("""
            INSERT INTO product_variant (id, product_id, name, price_cents, stock, image_url, position)
            SELECT #{variant.id}, id, #{variant.name}, #{variant.priceCents}, #{variant.stock}, #{variant.imageUrl}, #{position}
            FROM product WHERE tenant_id = #{tenantId} AND id = #{productId}
            """)
    void insertVariant(@Param("tenantId") String tenantId, @Param("productId") String productId,
                       @Param("variant") ProductVariant variant, @Param("position") int position);

    record WriteState(boolean published, int stock, Instant updatedAt, int priceCents) {}
}
