package com.commerceai.product;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

@Component
@Profile("redis-session")
class PublicCatalogCache {
    private static final Logger LOG = LoggerFactory.getLogger(PublicCatalogCache.class);
    private static final Duration DATA_TTL = Duration.ofSeconds(30);
    private static final Duration GENERATION_TTL = Duration.ofHours(1);
    private static final int MAX_PAYLOAD_BYTES = 1024 * 1024;
    private static final TypeReference<List<PublicCatalogProduct>> PRODUCT_LIST = new TypeReference<>() {};
    private static final TypeReference<Product> PRODUCT = new TypeReference<>() {};

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final String namespace;

    PublicCatalogCache(StringRedisTemplate redis, JsonMapper json,
                       @Value("${xinghe.catalog.redis.namespace:xinghe-mall:cache:catalog:v1}") String namespace) {
        this.redis = redis;
        this.json = json;
        this.namespace = namespace;
    }

    List<PublicCatalogProduct> list(String shop, Supplier<List<PublicCatalogProduct>> load) {
        return get(shop, "list", PRODUCT_LIST, load);
    }

    Product product(String shop, String id, Supplier<Product> load) {
        if (id.length() > 36) return load.get();
        return get(shop, "product:" + id, PRODUCT, load);
    }

    private <T> T get(String shop, String resource, TypeReference<T> type, Supplier<T> load) {
        String key = null;
        try {
            String generation = generation(shop);
            if (generation != null) {
                key = shopPrefix(shop) + generation + ":" + resource;
                String cached = redis.opsForValue().get(key);
                if (cached != null) {
                    T data = json.readValue(cached, type);
                    if (data != null) return data;
                }
            }
        } catch (DataAccessException | JacksonException error) {
            LOG.debug("Public catalog cache read failed, using MySQL", error);
        }

        T data = load.get();
        if (key != null) {
            try {
                byte[] payload = json.writeValueAsBytes(data);
                if (payload.length <= MAX_PAYLOAD_BYTES) {
                    redis.opsForValue().set(key, new String(payload, StandardCharsets.UTF_8), DATA_TTL);
                }
            } catch (DataAccessException | JacksonException error) {
                LOG.debug("Public catalog cache fill failed", error);
            }
        }
        return data;
    }

    private String generation(String shop) {
        String key = shopPrefix(shop) + "generation";
        var values = redis.opsForValue();
        String current = values.get(key);
        if (current != null) return current;

        String next = UUID.randomUUID().toString();
        return Boolean.TRUE.equals(values.setIfAbsent(key, next, GENERATION_TTL)) ? next : values.get(key);
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void invalidate(PublicCatalogChanged change) {
        try {
            // Earlier reads can only fill the previous generation. Its entries expire on their own.
            redis.delete(shopPrefix(change.shopId()) + "generation");
        } catch (DataAccessException error) {
            LOG.warn("Public catalog cache invalidation failed; cached entries will expire", error);
        }
    }

    private String shopPrefix(String shop) {
        return namespace + ":" + shop + ":";
    }
}
