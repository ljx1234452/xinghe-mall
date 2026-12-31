package com.commerceai.product;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PublicCoverCacheTest {
    @Test
    void overwritesSingleSlotPerShopAndProductWithoutGrowingKeyCount() {
        var cache = new PublicCoverCache(4, 1024);
        byte[] v1 = new byte[] {1, 2, 3, 4};
        byte[] v2 = new byte[] {9, 8, 7, 6, 5, 4};

        cache.put("shop-a", "p1", "\"v1\"", v1);
        assertThat(cache.size()).isEqualTo(1);
        assertThat(cache.totalBytes()).isEqualTo(4);
        assertThat(cache.get("shop-a", "p1", "\"v1\"")).contains(v1);

        cache.put("shop-a", "p1", "\"v2\"", v2);
        assertThat(cache.size()).isEqualTo(1);
        assertThat(cache.totalBytes()).isEqualTo(6);
        assertThat(cache.get("shop-a", "p1", "\"v1\"")).isEmpty();
        assertThat(cache.get("shop-a", "p1", "\"v2\"")).contains(v2);
    }

    @Test
    void evictsLeastRecentlyUsedEntriesWhenEntryLimitExceeded() {
        var cache = new PublicCoverCache(2, 1024);
        byte[] a = new byte[10];
        byte[] b = new byte[10];
        byte[] c = new byte[10];

        cache.put("s", "p1", "\"e1\"", a);
        cache.put("s", "p2", "\"e2\"", b);
        // Touch p1 so p2 becomes least recently used.
        assertThat(cache.get("s", "p1", "\"e1\"")).isPresent();

        cache.put("s", "p3", "\"e3\"", c);
        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.totalBytes()).isEqualTo(20);
        assertThat(cache.get("s", "p2", "\"e2\"")).isEmpty();
        assertThat(cache.get("s", "p1", "\"e1\"")).isPresent();
        assertThat(cache.get("s", "p3", "\"e3\"")).isPresent();
    }

    @Test
    void evictsEldestEntriesWhenByteBudgetExceededAndSkipsOversizedEntry() {
        var cache = new PublicCoverCache(10, 100);
        cache.put("s", "p1", "\"e1\"", new byte[40]);
        cache.put("s", "p2", "\"e2\"", new byte[40]);
        cache.put("s", "p3", "\"e3\"", new byte[40]);

        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.totalBytes()).isEqualTo(80);
        assertThat(cache.get("s", "p1", "\"e1\"")).isEmpty();
        assertThat(cache.get("s", "p2", "\"e2\"")).isPresent();
        assertThat(cache.get("s", "p3", "\"e3\"")).isPresent();

        // Single entry larger than total byte budget must be ignored without clearing warm entries.
        cache.put("s", "huge", "\"eh\"", new byte[101]);
        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.totalBytes()).isEqualTo(80);
        assertThat(cache.get("s", "huge", "\"eh\"")).isEmpty();
    }
}
