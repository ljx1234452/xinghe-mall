package com.commerceai.product;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 公开商品封面 PNG 缩略图的线程安全有界 LRU 内存缓存（普通模式与 {@code redis-session} 模式均生效）。
 * <p>
 * 内存安全不变量：
 * 1. 按 {@code (shopId, productId)} 单槽位覆盖存储，记录当前 {@code etag} 与渲染后的 PNG 字节，不按历史版本无限追加键；
 * 2. 严格限制最大条目数（默认 128 项）与总字节数上限（默认 16 MiB），写入超限时按最久未使用顺序逐出；
 * 3. 单张 PNG 超过总字节上限时直接跳过缓存，避免驱逐全部已有热数据。
 */
@Component
class PublicCoverCache {
    static final int DEFAULT_MAX_ENTRIES = 128;
    static final int DEFAULT_MAX_TOTAL_BYTES = 16 * 1024 * 1024;

    private final int maxEntries;
    private final int maxTotalBytes;
    private final LinkedHashMap<CoverKey, Entry> entries = new LinkedHashMap<>(64, 0.75f, true);
    private int totalBytes;

    @Autowired
    PublicCoverCache() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_TOTAL_BYTES);
    }

    PublicCoverCache(int maxEntries, int maxTotalBytes) {
        if (maxEntries < 1 || maxTotalBytes < 1) {
            throw new IllegalArgumentException("Cache limits must be positive");
        }
        this.maxEntries = maxEntries;
        this.maxTotalBytes = maxTotalBytes;
    }

    synchronized Optional<byte[]> get(String shopId, String productId, String expectedEtag) {
        Entry entry = entries.get(new CoverKey(shopId, productId));
        if (entry == null || !entry.etag().equals(expectedEtag)) {
            return Optional.empty();
        }
        return Optional.of(entry.png());
    }

    synchronized void put(String shopId, String productId, String etag, byte[] png) {
        if (png == null || png.length == 0 || png.length > maxTotalBytes) {
            return;
        }
        CoverKey key = new CoverKey(shopId, productId);
        Entry previous = entries.put(key, new Entry(etag, png));
        if (previous != null) {
            totalBytes -= previous.png().length;
        }
        totalBytes += png.length;
        evictIfNeeded();
    }

    synchronized void evict(String shopId, String productId) {
        Entry removed = entries.remove(new CoverKey(shopId, productId));
        if (removed != null) {
            totalBytes -= removed.png().length;
        }
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized int totalBytes() {
        return totalBytes;
    }

    private void evictIfNeeded() {
        Iterator<Map.Entry<CoverKey, Entry>> iterator = entries.entrySet().iterator();
        while ((entries.size() > maxEntries || totalBytes > maxTotalBytes) && iterator.hasNext()) {
            Map.Entry<CoverKey, Entry> eldest = iterator.next();
            totalBytes -= eldest.getValue().png().length;
            iterator.remove();
        }
    }

    private record CoverKey(String shopId, String productId) {}

    private record Entry(String etag, byte[] png) {}
}
