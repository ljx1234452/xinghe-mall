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
