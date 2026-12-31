package com.commerceai.product;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PublicMallServiceTest {
    private static final String TINY_PNG = "data:image/png;base64,"
            + "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPQCN8NAAHlATsYVVpQAAAAAElFTkSuQmCC";

    private final PublicMallMapper mapper = mock(PublicMallMapper.class);
    private final PublicCoverCache coverCache = new PublicCoverCache();
    private final PublicMallService service = new PublicMallService(mapper, coverCache, Optional.empty());

    @Test
    void homeValidatesLimitsAndSlicesMaxCachedSnapshotInMemory() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.home(0, 12)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.home(21, 12)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.home(6, 25)).getStatusCode());

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var json = JsonMapper.builder().build();
        var catalogCache = new PublicCatalogCache(redis, json, "test:catalog");
        var cachedService = new PublicMallService(mapper, coverCache, Optional.of(catalogCache));

        Instant updated = Instant.parse("2026-12-31T01:02:03.123456Z");
        when(values.get("test:catalog:global:generation")).thenReturn("gen-1");
        when(mapper.countEnabledShops()).thenReturn(3L);
        when(mapper.countPublishedProducts()).thenReturn(5L);
        when(mapper.findFeaturedShops(PublicMallService.MAX_HOME_SHOPS)).thenReturn(List.of(
                new PublicMallMapper.ShopCardRow("a", "星河店A", 3, 2),
                new PublicMallMapper.ShopCardRow("b", "星河店B", 2, 2),
                new PublicMallMapper.ShopCardRow("c", "星河店C", 0, 0)));
        when(mapper.findShopPreviewCovers(List.of("a", "b", "c"))).thenReturn(List.of(
                new PublicMallMapper.ShopPreviewCoverRow("a", "p1", updated)));
        when(mapper.findLatestProducts(PublicMallService.MAX_HOME_PRODUCTS)).thenReturn(List.of(
                new PublicMallMapper.ProductRow("p1", "a", "星河店A", "蓝牙耳机", 9900, 12900, 5, true, updated),
                new PublicMallMapper.ProductRow("p2", "b", "星河店B", "无线鼠标", 5900, 5900, 0, false, updated),
                new PublicMallMapper.ProductRow("p3", "a", "星河店A", "机械键盘", 29900, 39900, 8, true, updated)));

        // First call populates single max slice (20, 24) and returns requested (2, 2).
        var first = cachedService.home(2, 2);
        assertThat(first.featuredShops()).hasSize(2);
        assertThat(first.latestProducts()).hasSize(2);
        assertThat(first.featuredShops().getFirst().previewCovers()).containsExactly(
                "/api/shops/a/products/p1/cover?v=" + updated.getEpochSecond() + "-" + updated.getNano());

        ArgumentCaptor<String> storedPayload = ArgumentCaptor.forClass(String.class);
        verify(values).set(eq("test:catalog:global:gen-1:home"), storedPayload.capture(), any());

        // Second call with different limits hits the same cached max slice without querying MySQL again.
        when(values.get("test:catalog:global:gen-1:home")).thenReturn(storedPayload.getValue());
        var second = cachedService.home(1, 3);
        assertThat(second.featuredShops()).hasSize(1);
        assertThat(second.latestProducts()).hasSize(3);
        verify(mapper, times(1)).findFeaturedShops(PublicMallService.MAX_HOME_SHOPS);

        // Invalidation deletes both shop and global generation keys in a single round-trip.
        catalogCache.invalidate(new PublicCatalogChanged("a"));
        verify(redis).delete(List.of("test:catalog:a:generation", "test:catalog:global:generation"));
    }

    @Test
    void searchProductsValidatesParametersAndSearchesNumericTextAsNamePatternNotProductNo() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.searchProducts("a".repeat(81), null, false, null, null, "updatedDesc", 1, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.searchProducts("", null, false, 500, 200, "updatedDesc", 1, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.searchProducts("", "../bad", false, null, null, "updatedDesc", 1, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.searchProducts("", null, false, null, null, "updatedDesc", 101, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.searchProducts("", null, false, null, null, "productNoAsc", 1, 20)).getStatusCode());

        Instant updated = Instant.parse("2026-12-31T02:00:00Z");
        when(mapper.countSearchProducts(any())).thenReturn(1L);
        when(mapper.searchProducts(any(), eq("updatedDesc"), eq(20), eq(0L))).thenReturn(List.of(
                new PublicMallMapper.ProductRow("p1", "a", "星河店", "2025 新款 A+ 耳机", 19900, 19900, 3, true, updated)));

        var page = service.searchProducts("  2025 A+  ", "a", true, 1000, 50000, "updatedDesc", 5, 20);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.totalPages()).isEqualTo(1);
        assertThat(page.items()).hasSize(1);

        var filterCaptor = ArgumentCaptor.forClass(PublicMallMapper.ProductSearchFilter.class);
        verify(mapper).countSearchProducts(filterCaptor.capture());
        assertThat(filterCaptor.getValue().keywordPattern()).isEqualTo("2025 [Aa]\\+");
        assertThat(filterCaptor.getValue().shopId()).isEqualTo("a");
        assertThat(filterCaptor.getValue().inStock()).isTrue();
    }

    @Test
    void publicCoverPerformsTwoPhaseMetadataCheckEtag304AndBoundedLruCaching() {
        Instant t1 = Instant.parse("2026-12-31T03:00:00.123456Z");
        Instant t2 = Instant.parse("2026-12-31T04:00:00.123456Z");

        // Disabled shop or unpublished draft returns 404 at phase 1 without reading MEDIUMTEXT.
        when(mapper.findPublicCoverMeta("closed", "p1")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> service.publicCover("closed", "p1", null)).getStatusCode());
        verify(mapper, never()).findPublicCoverImage(anyString(), anyString());

        // Missing image flag also returns 404 at phase 1.
        when(mapper.findPublicCoverMeta("a", "no-img")).thenReturn(Optional.of(new PublicMallMapper.CoverMeta(t1, false)));
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> service.publicCover("a", "no-img", null)).getStatusCode());
        verify(mapper, never()).findPublicCoverImage(anyString(), anyString());

        // Valid published cover: phase 1 + phase 2 + cache fill.
        when(mapper.findPublicCoverMeta("a", "p1")).thenReturn(Optional.of(new PublicMallMapper.CoverMeta(t1, true)));
        when(mapper.findPublicCoverImage("a", "p1")).thenReturn(Optional.of(TINY_PNG));

        var first = service.publicCover("a", "p1", null);
        assertThat(first.notModified()).isFalse();
        assertThat(first.png()).isNotEmpty();
        assertThat(first.etag()).startsWith("\"").endsWith("\"");
        assertThat(coverCache.size()).isEqualTo(1);
        verify(mapper, times(1)).findPublicCoverImage("a", "p1");

        // If-None-Match hit returns 304 without reading MEDIUMTEXT.
        var notModified = service.publicCover("a", "p1", "W/" + first.etag());
        assertThat(notModified.notModified()).isTrue();
        assertThat(notModified.png()).isNull();
        verify(mapper, times(1)).findPublicCoverImage("a", "p1");

        // Second request without If-None-Match hits LRU cache without reading MEDIUMTEXT.
        var cached = service.publicCover("a", "p1", null);
        assertThat(cached.notModified()).isFalse();
        assertThat(cached.png()).isEqualTo(first.png());
        verify(mapper, times(1)).findPublicCoverImage("a", "p1");

        // Updated timestamp invalidates ETag and overwrites the same single slot in LRU cache.
        when(mapper.findPublicCoverMeta("a", "p1")).thenReturn(Optional.of(new PublicMallMapper.CoverMeta(t2, true)));
        var refreshed = service.publicCover("a", "p1", first.etag());
        assertThat(refreshed.notModified()).isFalse();
        assertThat(refreshed.etag()).isNotEqualTo(first.etag());
        assertThat(coverCache.size()).isEqualTo(1);
        verify(mapper, times(2)).findPublicCoverImage("a", "p1");
    }

    @Test
    void shopsValidatesParametersAndClampsPage() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.shops("a".repeat(81), false, "default", 1, 12)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.shops("", false, "badSort", 1, 12)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.shops("", false, "newest", 101, 12)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.shops("", false, "newest", 1, 15)).getStatusCode());

        when(mapper.countShops(null, true)).thenReturn(0L);
        var empty = service.shops("   ", true, "newest", 3, 12);
        assertThat(empty.items()).isEmpty();
        assertThat(empty.page()).isEqualTo(1);
        assertThat(empty.totalPages()).isZero();
        verify(mapper, never()).findShops(any(), eq(true), anyString(), anyInt(), anyLong());
    }
}
