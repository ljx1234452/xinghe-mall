package com.commerceai.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * 顾客人工客服未读消息数 Redis 短期缓存（仅在 {@code redis-session} Profile 下激活，TTL 15 秒）。
 *
 * <p>防脏回填并发协议（Claim-and-CAS + 事务提交后失效）：
 * <ul>
 *   <li>读未命中时先通过 {@code SET NX} 写入唯一占位令牌 {@code loading:<uuid>}，仅在回源 MySQL 统计完成后键仍等于该令牌时才通过 Lua 脚本 {@link #STORE_IF_CURRENT} 写入数值。</li>
 *   <li>写事务（商家发消息、顾客标已读或删会话）在 {@code afterCommit} 阶段直接 {@code DELETE} 缓存键；即便此时并发读刚完成旧数据统计，其占位令牌已被删除，CAS 必败，从而杜绝并发读写导致的旧值覆盖。</li>
 * </ul>
 */
@Component
@Profile("redis-session")
class CustomerUnreadCache {
    private static final Logger log = LoggerFactory.getLogger(CustomerUnreadCache.class);
    private static final String PREFIX = "xinghe-mall:support:customer-unread:";
    private static final String LOADING = "loading:";
    private static final Duration TTL = Duration.ofSeconds(15);
    // Deleting the key after a write also prevents an in-flight count from filling it with old data.
    private static final RedisScript<Long> STORE_IF_CURRENT = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
                return 1
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;

    CustomerUnreadCache(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 读取未读消息数：命中数值缓存直接返回；未命中或处于他人加载中时回源数据库查询，Redis 故障时静默降级直连 MySQL。 */
    long get(String customer, LongSupplier countUnread) {
        String key = PREFIX + customer;
        String claim = null;
        try {
            var values = redis.opsForValue();
            String cached = values.get(key);
            if (cached == null) {
                String token = LOADING + UUID.randomUUID();
                if (Boolean.TRUE.equals(values.setIfAbsent(key, token, TTL))) claim = token;
            } else if (!cached.startsWith(LOADING)) {
                return Long.parseLong(cached);
            }
        } catch (DataAccessException | NumberFormatException error) {
            log.debug("Unread cache read failed, counting unread messages in MySQL", error);
        }

        long count = countUnread.getAsLong();
        if (claim != null) {
            try {
                redis.execute(STORE_IF_CURRENT, List.of(key), claim, Long.toString(count), Long.toString(TTL.toMillis()));
            } catch (DataAccessException error) {
                log.debug("Unread cache fill failed", error);
            }
        }
        return count;
    }

    /** 注册当前数据库事务提交后的缓存淘汰钩子（早于 {@link SupportNotifications} 的事务事件推送执行，确保前端收到刷新通知后来拉取时必定读到最新计数）。 */
    void evictAfterCommit(String customer) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redis.delete(PREFIX + customer);
                } catch (DataAccessException error) {
                    log.warn("Unread cache eviction failed; the key will expire", error);
                }
            }
        });
    }
}
