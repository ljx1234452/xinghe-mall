package com.commerceai.product;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * C 端公开商城首页聚合、营业店铺目录、全站商品检索与公开封面缩略图服务。
 * <p>
 * 关键设计与安全不变量：
 * 1. 位于 {@code com.commerceai.product} 包内，直接复用包级 {@link PublicCatalogCache}、{@link PublicCoverCache} 与 {@link MerchantProductThumbnail}；
 * 2. 首页在启用 Redis 缓存时按全局世代仅缓存单份最大切片（{@code shopLimit=20, productLimit=24}），在内存按请求裁剪，杜绝入参组合膨胀缓存；
 * 3. 全站商品搜索严禁匹配 {@code product_no} 与 {@code p.id}，仅对商品名与店铺名做 ASCII 大小写不敏感字面量匹配，页码上限收敛至 100；
 * 4. 公开封面采用两阶段查询 + {@code ETag/304} + 单槽位有界 LRU，停业店或草稿首阶段即返 404，不读 {@code MEDIUMTEXT} 亦不命中缓存。
 */
@Service
public class PublicMallService {
    static final int MAX_HOME_SHOPS = 20;
    static final int MAX_HOME_PRODUCTS = 24;
    static final int MAX_PAGE = 100;
    private static final int MAX_PRICE_CENTS = 999_999_999;
    private static final Pattern SHOP_ID = Pattern.compile("[a-z0-9-]{1,32}");
    private static final Set<String> SHOP_SORTS = Set.of("default", "newest", "nameAsc");
    private static final Set<Integer> SHOP_PAGE_SIZES = Set.of(12, 20, 24, 50);
    private static final Set<String> PRODUCT_SORTS = Set.of("updatedDesc", "priceAsc", "priceDesc");
    private static final Set<Integer> PRODUCT_PAGE_SIZES = Set.of(12, 20, 24, 40);

    private final PublicMallMapper mapper;
    private final PublicCoverCache coverCache;
    private final Optional<PublicCatalogCache> catalogCache;
    private final TransactionTemplate repeatableReadTx;

    @Autowired
    PublicMallService(PublicMallMapper mapper, PublicCoverCache coverCache,
                      Optional<PublicCatalogCache> catalogCache,
                      ObjectProvider<PlatformTransactionManager> transactionManager) {
        this(mapper, coverCache, catalogCache, buildRepeatableReadTx(transactionManager.getIfAvailable()));
    }

    PublicMallService(PublicMallMapper mapper, PublicCoverCache coverCache,
                      Optional<PublicCatalogCache> catalogCache) {
        this(mapper, coverCache, catalogCache, (TransactionTemplate) null);
    }

    private PublicMallService(PublicMallMapper mapper, PublicCoverCache coverCache,
                              Optional<PublicCatalogCache> catalogCache, TransactionTemplate repeatableReadTx) {
        this.mapper = mapper;
        this.coverCache = coverCache;
        this.catalogCache = catalogCache;
        this.repeatableReadTx = repeatableReadTx;
    }

    private static TransactionTemplate buildRepeatableReadTx(PlatformTransactionManager manager) {
        if (manager == null) return null;
        var template = new TransactionTemplate(manager);
        template.setReadOnly(true);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return template;
    }

    /** 顾客商城首页聚合：校验数量边界，在 Redis 缓存模式下命中单份最大切片并在内存中裁剪返回。 */
    public MallHome home(int shopLimit, int productLimit) {
        if (shopLimit < 1 || shopLimit > MAX_HOME_SHOPS || productLimit < 1 || productLimit > MAX_HOME_PRODUCTS) {
            throw badRequest("首页数量参数无效");
        }
        if (catalogCache.isPresent()) {
            MallHome cached = catalogCache.get().home(() -> inRepeatableRead(() -> loadHome(MAX_HOME_SHOPS, MAX_HOME_PRODUCTS)));
            return sliceHome(cached, shopLimit, productLimit);
        }
        return inRepeatableRead(() -> loadHome(shopLimit, productLimit));
    }

    /** 营业店铺分页列表：支持店铺名关键词、仅看有商品店铺、排序与分页。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ShopPage shops(String rawQuery, boolean hasProducts, String sort, int page, int pageSize) {
        if (!SHOP_SORTS.contains(sort) || page < 1 || page > MAX_PAGE || !SHOP_PAGE_SIZES.contains(pageSize)) {
            throw badRequest("店铺筛选、排序或分页参数无效");
        }
        String pattern = queryPattern(rawQuery);
        long total = mapper.countShops(pattern, hasProducts);
        int totalPages = totalPages(total, pageSize);
        int effectivePage = total == 0 ? 1 : Math.min(page, totalPages);
        long offset = (long) (effectivePage - 1) * pageSize;
        List<PublicShopCard> items = total == 0
                ? List.of()
                : attachPreviewCovers(mapper.findShops(pattern, hasProducts, sort, pageSize, offset));
        return new ShopPage(items, total, effectivePage, pageSize, totalPages);
    }

    /** 全站已上架商品跨店搜索：仅匹配营业店铺的已上架商品，不暴露且不检索 {@code product_no}。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductSearchPage searchProducts(String rawQuery, String rawShopId, boolean inStock,
                                            Integer minPriceCents, Integer maxPriceCents,
                                            String sort, int page, int pageSize) {
        if (!PRODUCT_SORTS.contains(sort) || page < 1 || page > MAX_PAGE || !PRODUCT_PAGE_SIZES.contains(pageSize)) {
            throw badRequest("商品搜索的排序或分页参数无效");
        }
        if (invalidPriceBound(minPriceCents) || invalidPriceBound(maxPriceCents)
                || (minPriceCents != null && maxPriceCents != null && minPriceCents > maxPriceCents)) {
            throw badRequest("价格区间无效，请检查最低和最高售价");
        }
        String pattern = queryPattern(rawQuery);
        String shopId = normalizeShopId(rawShopId);
        var filter = new PublicMallMapper.ProductSearchFilter(pattern, shopId, inStock, minPriceCents, maxPriceCents);
        long total = mapper.countSearchProducts(filter);
        int totalPages = totalPages(total, pageSize);
        int effectivePage = total == 0 ? 1 : Math.min(page, totalPages);
        long offset = (long) (effectivePage - 1) * pageSize;
        List<PublicProductSummary> items = total == 0
                ? List.of()
                : mapper.searchProducts(filter, sort, pageSize, offset).stream().map(PublicMallService::toProductSummary).toList();
        return new ProductSearchPage(items, total, effectivePage, pageSize, totalPages);
    }

    /**
     * 公开商品封面两阶段加载：
     * 1. 单条原子联表查询轻量元数据，校验店铺营业、商品上架与存在图片（不读 {@code MEDIUMTEXT}）；
     * 2. 比对 {@code If-None-Match} 命中则返回 {@code notModified}；
     * 3. 查单槽位有界 LRU 缓存，未命中再回源原图并安全缩放至 320px PNG 后回填缓存。
     */
    public CoverResult publicCover(String shopId, String id, String ifNoneMatch) {
        if (shopId == null || !SHOP_ID.matcher(shopId).matches() || id == null || id.isBlank() || id.length() > 36) {
            throw coverNotFound();
        }
        var meta = mapper.findPublicCoverMeta(shopId, id)
                .filter(PublicMallMapper.CoverMeta::hasImage)
                .orElseThrow(PublicMallService::coverNotFound);
        String etag = computeEtag(shopId, id, meta.updatedAt());
        if (matchesIfNoneMatch(ifNoneMatch, etag)) {
            return new CoverResult(etag, null, true);
        }
        Optional<byte[]> cached = coverCache.get(shopId, id, etag);
        if (cached.isPresent()) {
            return new CoverResult(etag, cached.get(), false);
        }
        String rawCover = mapper.findPublicCoverImage(shopId, id).orElseThrow(PublicMallService::coverNotFound);
        byte[] png = MerchantProductThumbnail.png(rawCover, MerchantProductThumbnail.PUBLIC_COVER_EDGE)
                .orElseThrow(PublicMallService::coverNotFound);
        coverCache.put(shopId, id, etag, png);
        return new CoverResult(etag, png, false);
    }

    private MallHome loadHome(int shopLimit, int productLimit) {
        long shopCount = mapper.countEnabledShops();
        long productCount = mapper.countPublishedProducts();
        List<PublicShopCard> shops = attachPreviewCovers(mapper.findFeaturedShops(shopLimit));
        List<PublicProductSummary> products = mapper.findLatestProducts(productLimit).stream()
                .map(PublicMallService::toProductSummary)
                .toList();
        return new MallHome(new Stats(shopCount, productCount), shops, products);
    }

    private MallHome inRepeatableRead(Supplier<MallHome> supplier) {
        if (repeatableReadTx == null) return supplier.get();
        return repeatableReadTx.execute(status -> supplier.get());
    }

    static MallHome sliceHome(MallHome full, int shopLimit, int productLimit) {
        List<PublicShopCard> shops = full.featuredShops().size() <= shopLimit
                ? full.featuredShops()
                : List.copyOf(full.featuredShops().subList(0, shopLimit));
        List<PublicProductSummary> products = full.latestProducts().size() <= productLimit
                ? full.latestProducts()
                : List.copyOf(full.latestProducts().subList(0, productLimit));
        return new MallHome(full.stats(), shops, products);
    }

    private List<PublicShopCard> attachPreviewCovers(List<PublicMallMapper.ShopCardRow> rows) {
        if (rows.isEmpty()) return List.of();
        List<String> shopIds = rows.stream().map(PublicMallMapper.ShopCardRow::id).toList();
        Map<String, List<String>> coversByShop = new HashMap<>();
        for (var cover : mapper.findShopPreviewCovers(shopIds)) {
            coversByShop.computeIfAbsent(cover.shopId(), ignored -> new ArrayList<>(3))
                    .add(publicCoverUrl(cover.shopId(), cover.productId(), cover.updatedAt()));
        }
        return rows.stream()
                .map(row -> new PublicShopCard(
                        row.id(),
                        row.name(),
                        row.productCount(),
                        row.inStockProductCount(),
                        List.copyOf(coversByShop.getOrDefault(row.id(), List.of()))))
                .toList();
    }

    private static PublicProductSummary toProductSummary(PublicMallMapper.ProductRow row) {
        String coverUrl = row.hasCover() ? publicCoverUrl(row.shopId(), row.id(), row.updatedAt()) : "";
        return new PublicProductSummary(
                row.id(),
                row.shopId(),
                row.shopName(),
                row.name(),
                row.priceCents(),
                row.maxPriceCents(),
                row.stock(),
                coverUrl,
                row.updatedAt());
    }

    static String publicCoverUrl(String shopId, String productId, Instant updatedAt) {
        String base = "/api/shops/" + UriUtils.encodePathSegment(shopId, StandardCharsets.UTF_8)
                + "/products/" + UriUtils.encodePathSegment(productId, StandardCharsets.UTF_8)
                + "/cover";
        if (updatedAt == null) return base;
        String version = updatedAt.getEpochSecond() + "-" + updatedAt.getNano();
        return base + "?v=" + version;
    }

    static String computeEtag(String shopId, String productId, Instant updatedAt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String payload = shopId + "\0" + productId + "\0"
                    + (updatedAt == null ? "0" : updatedAt.getEpochSecond() + "." + updatedAt.getNano());
            byte[] hash = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            return "\"" + HexFormat.of().formatHex(hash, 0, 16) + "\"";
        } catch (NoSuchAlgorithmException unreachable) {
            throw new IllegalStateException(unreachable);
        }
    }

    static boolean matchesIfNoneMatch(String header, String etag) {
        if (header == null || header.isBlank()) return false;
        String trimmed = header.trim();
        if ("*".equals(trimmed)) return true;
        for (String part : trimmed.split(",")) {
            String candidate = part.trim();
            if (candidate.startsWith("W/")) {
                candidate = candidate.substring(2).trim();
            }
            if (candidate.equals(etag)) return true;
        }
        return false;
    }

    private static String queryPattern(String rawQuery) {
        String trimmed = ProductSearchText.trimQuery(rawQuery);
        if (trimmed.isEmpty()) return null;
        if (trimmed.codePointCount(0, trimmed.length()) > ProductSearchText.MAX_QUERY_CODE_POINTS) {
            throw badRequest("搜索关键词最多 80 个字符");
        }
        return ProductSearchText.asciiInsensitiveLiteral(trimmed);
    }

    private static String normalizeShopId(String rawShopId) {
        if (rawShopId == null || rawShopId.isBlank()) return null;
        String shopId = rawShopId.strip();
        if (!SHOP_ID.matcher(shopId).matches()) {
            throw badRequest("店铺编号格式无效");
        }
        return shopId;
    }

    private static boolean invalidPriceBound(Integer priceCents) {
        return priceCents != null && (priceCents < 0 || priceCents > MAX_PRICE_CENTS);
    }

    private static int totalPages(long total, int pageSize) {
        return total == 0 ? 0 : (int) ((total + pageSize - 1) / pageSize);
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException coverNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "商品封面暂不可用");
    }

    public record Stats(long shopCount, long productCount) {}

    public record PublicShopCard(String id, String name, long productCount, long inStockProductCount,
                                 List<String> previewCovers) {}

    public record PublicProductSummary(String id, String shopId, String shopName, String name,
                                       int priceCents, int maxPriceCents, int stock,
                                       String coverUrl, Instant updatedAt) {}

    public record MallHome(Stats stats, List<PublicShopCard> featuredShops, List<PublicProductSummary> latestProducts) {}

    public record ShopPage(List<PublicShopCard> items, long total, int page, int pageSize, int totalPages) {}

    public record ProductSearchPage(List<PublicProductSummary> items, long total, int page, int pageSize, int totalPages) {}

    public record CoverResult(String etag, byte[] png, boolean notModified) {}
}
