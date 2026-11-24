package com.commerceai.product;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;

@Service
public class MerchantProductQueryService {
    private static final Set<String> SORTS = Set.of("updatedDesc", "updatedAsc", "stockAsc", "stockDesc",
            "nameAsc", "nameDesc", "priceAsc", "priceDesc");
    private static final Set<String> STOCKS = Set.of("all", "in", "out");
    private static final int MAX_PRICE_CENTS = 999_999_999;
    private final MerchantProductQueryMapper mapper;
    private final ProductMapper productMapper;

    public MerchantProductQueryService(MerchantProductQueryMapper mapper, ProductMapper productMapper) {
        this.mapper = mapper;
        this.productMapper = productMapper;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductPage page(String tenantId, String query, String status, String stock, String sort, int page,
                            int pageSize, Integer minPriceCents, Integer maxPriceCents) {
        Boolean published = switch (status) {
            case "all" -> null;
            case "published" -> true;
            case "unpublished" -> false;
            default -> throw invalidQuery("商品状态无效");
        };
        if (!STOCKS.contains(stock) || !SORTS.contains(sort) || page < 1 || (pageSize != 20 && pageSize != 50)) {
            throw invalidQuery("商品筛选、排序或分页参数无效");
        }

        if (invalidBound(minPriceCents) || invalidBound(maxPriceCents)
                || (minPriceCents != null && maxPriceCents != null && minPriceCents > maxPriceCents)) {
            throw invalidQuery("价格区间无效，请检查最低和最高售价");
        }

        var filter = filterFor(query, stock, minPriceCents, maxPriceCents);
        var counts = mapper.countMatching(tenantId, filter);
        long total = published == null ? counts.all() : (published ? counts.published() : counts.unpublished());
        long storeTotal = filter.namePattern() == null && !filter.noMatch() && "all".equals(stock)
                && minPriceCents == null && maxPriceCents == null
                ? counts.all() : mapper.countStore(tenantId);
        int effectivePage = (int) Math.min(page, total == 0 ? 1L : 1 + (total - 1) / pageSize);
        long offset = (long) (effectivePage - 1) * pageSize;
        List<PageItem> items = total == 0 ? List.of() : mapper.findPage(tenantId, filter, published, sort, pageSize, offset)
                .stream().map(row -> new PageItem(row.id(), row.name(), row.priceCents(), row.stock(), row.published(),
                        coverUrl(row), row.updatedAt(), row.updatedAt().toString(), row.maxPriceCents(), row.variantCount(),
                        row.outOfStockVariantCount())).toList();
        return new ProductPage(items, total, counts, storeTotal, effectivePage, pageSize);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(String tenantId, String id) {
        var product = mapper.findProduct(tenantId, id).orElseThrow(MerchantProductQueryService::notFound);
        List<ProductVariant> variants = productMapper.findVariants(tenantId, id).stream()
                .map(variant -> new ProductVariant(variant.id(), variant.name(), variant.priceCents(), variant.stock(),
                        MerchantProductThumbnail.normalizedCover(variant.imageUrl())))
                .toList();
        int maxPriceCents = variants.stream().mapToInt(ProductVariant::priceCents).max().orElse(product.priceCents());
        int outOfStockVariantCount = (int) variants.stream().filter(variant -> variant.stock() == 0).count();
        return new Detail(product.id(), product.name(), product.priceCents(), product.stock(), product.published(),
                MerchantProductThumbnail.normalizedCover(product.imageUrl()), product.description(), product.updatedAt(),
                product.updatedAt().toString(), maxPriceCents, variants.size(), outOfStockVariantCount, variants);
    }

    public byte[] thumbnail(String tenantId, String id) {
        String cover = mapper.findCover(tenantId, id).orElseThrow(MerchantProductQueryService::notFound);
        return MerchantProductThumbnail.png(cover).orElseThrow(MerchantProductQueryService::notFound);
    }

    public List<OutOfStockItem> outOfStock(String tenantId) {
        return mapper.findOutOfStock(tenantId).stream()
                .map(row -> new OutOfStockItem(row.id(), row.name(), row.stock(), row.published(), row.updatedAt().toString()))
                .toList();
    }

    private static boolean invalidBound(Integer priceCents) {
        return priceCents != null && (priceCents < 0 || priceCents > MAX_PRICE_CENTS);
    }

    private static MerchantProductQueryMapper.Filter filterFor(String rawQuery, String stock,
                                                               Integer minPriceCents, Integer maxPriceCents) {
        String query = trimQuery(rawQuery);
        boolean noMatch = query.codePointCount(0, query.length()) > 80;
        String pattern = query.isEmpty() || noMatch ? null : asciiInsensitiveLiteral(query);
        String idPattern = pattern == null ? null : "\\A" + pattern + "\\z";
        return new MerchantProductQueryMapper.Filter(pattern, idPattern, stock, noMatch, minPriceCents, maxPriceCents);
    }

    private static String trimQuery(String query) {
        int start = 0;
        int end = query.length();
        while (start < end && querySpace(query.charAt(start))) start++;
        while (start < end && querySpace(query.charAt(end - 1))) end--;
        return query.substring(start, end);
    }

    private static boolean querySpace(char value) {
        return Character.isSpaceChar(value) || value == '\ufeff' || (value >= '\t' && value <= '\r');
    }

    // The case-sensitive MySQL match folds only ASCII letters by construction. User punctuation stays literal.
    private static String asciiInsensitiveLiteral(String query) {
        StringBuilder result = new StringBuilder();
        query.codePoints().forEach(letter -> {
            if ((letter >= 'A' && letter <= 'Z') || (letter >= 'a' && letter <= 'z')) {
                char ascii = (char) letter;
                result.append('[').append(Character.toUpperCase(ascii)).append(Character.toLowerCase(ascii)).append(']');
            } else {
                if ("\\^$.|?*+()[]{}".indexOf(letter) >= 0) result.append('\\');
                result.appendCodePoint(letter);
            }
        });
        return result.toString();
    }

    private static String coverUrl(MerchantProductQueryMapper.PageRow row) {
        return row.hasCover() ? "/api/merchant/products/" + UriUtils.encodePathSegment(row.id(), StandardCharsets.UTF_8) + "/cover" : "";
    }

    private static ResponseStatusException invalidQuery(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这件商品");
    }

    public record ProductPage(List<PageItem> items, long total, MerchantProductQueryMapper.StatusCounts counts,
                              long storeTotal, int page, int pageSize) {}

    public record PageItem(String id, String name, int priceCents, int stock, boolean published, String coverUrl,
                           Instant updatedAt, String version, int maxPriceCents, int variantCount,
                           int outOfStockVariantCount) {}

    public record Detail(String id, String name, int priceCents, int stock, boolean published, String imageUrl,
                         String description, Instant updatedAt, String version, int maxPriceCents, int variantCount,
                         int outOfStockVariantCount, List<ProductVariant> variants) {}

    public record OutOfStockItem(String id, String name, int stock, boolean published, String version) {}
}
