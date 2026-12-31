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

/**
 * 前台公开商品目录的店铺世代（Generation）Redis 缓存组件（仅在 {@code redis-session} Profile 下启用）。
 * <p>
 * 缓存一致性与容错机制：
 * - 按店铺维护一个 UUID 世代指针键（{@code <namespace>:<shop>:generation}，TTL 1 小时），实际列表与单品缓存键均拼接该世代标识（TTL 30 秒，单条上限 1 MB）；
 * - 当商品新增/编辑/上下架、订单扣减或释放库存、或店铺停业/恢复时，业务层发布 {@link PublicCatalogChanged}；
 * - {@link #invalidate} 通过 {@code @TransactionalEventListener(fallbackExecution = true)} 在事务提交后（或无外层事务的批量单项写入后）直接删除 {@code generation} 键：
 *   此举无需扫描删除大量历史缓存键，且在事务提交前已读到旧世代标识的并发慢读请求只会回填旧世代命名空间（随后自然过期），彻底避免读写并发导致的脏缓存驻留；
 * - Redis 读写或序列化异常时自动静默降级回源 MySQL。
 */
@Component
@Profile("redis-session")
class PublicCatalogCache {
    private static final Logger LOG = LoggerFactory.getLogger(PublicCatalogCache.class);
    private static final Duration DATA_TTL = Duration.ofSeconds(30);
    private static final Duration GENERATION_TTL = Duration.ofHours(1);
    private static final int MAX_PAYLOAD_BYTES = 1024 * 1024;
    private static final TypeReference<List<PublicCatalogProduct>> PRODUCT_LIST = new TypeReference<>() {};
    private static final TypeReference<Product> PRODUCT = new TypeReference<>() {};
    private static final TypeReference<PublicMallService.MallHome> MALL_HOME = new TypeReference<>() {};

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
        return get(shopPrefix(shop), "list", PRODUCT_LIST, load);
    }

    Product product(String shop, String id, Supplier<Product> load) {
        if (id.length() > 36) return load.get();
        return get(shopPrefix(shop), "product:" + id, PRODUCT, load);
    }

    /** 按全局世代仅缓存单份最大切片首页快照，避免不同 limit 组合导致缓存键膨胀。 */
    PublicMallService.MallHome home(Supplier<PublicMallService.MallHome> load) {
        return get(globalPrefix(), "home", MALL_HOME, load);
    }

    private <T> T get(String scopePrefix, String resource, TypeReference<T> type, Supplier<T> load) {
        String key = null;
        try {
            String generation = generation(scopePrefix);
            if (generation != null) {
                key = scopePrefix + generation + ":" + resource;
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

    /** 获取或原子初始化（{@code SETNX}）指定命名空间前缀下的目录缓存世代标识。 */
    private String generation(String scopePrefix) {
        String key = scopePrefix + "generation";
        var values = redis.opsForValue();
        String current = values.get(key);
        if (current != null) return current;

        String next = UUID.randomUUID().toString();
        return Boolean.TRUE.equals(values.setIfAbsent(key, next, GENERATION_TTL)) ? next : values.get(key);
    }

    /** 在写事务成功提交后（或非事务上下文执行后）单次往返同时删除店铺与全局世代指针。 */
    @TransactionalEventListener(fallbackExecution = true)
    public void invalidate(PublicCatalogChanged change) {
        try {
            // Earlier reads can only fill the previous generation. Its entries expire on their own.
            redis.delete(List.of(shopPrefix(change.shopId()) + "generation", globalPrefix() + "generation"));
        } catch (DataAccessException error) {
            LOG.warn("Public catalog cache invalidation failed; cached entries will expire", error);
        }
    }

    private String shopPrefix(String shop) {
        return namespace + ":" + shop + ":";
    }

    private String globalPrefix() {
        return namespace + ":global:";
    }
}
