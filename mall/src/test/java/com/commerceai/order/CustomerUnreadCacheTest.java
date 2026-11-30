package com.commerceai.order;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class CustomerUnreadCacheTest {
    private static final String CUSTOMER = "customer-test";
    private static final String KEY = "xinghe-mall:support:customer-unread:" + CUSTOMER;
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final LongSupplier mysql = mock(LongSupplier.class);
    private final CustomerUnreadCache cache = new CustomerUnreadCache(redis);

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void hitsCachedZeroWithoutQueryingMysqlOrExtendingExpiry() {
        when(values.get(KEY)).thenReturn("0");

        assertThat(cache.get(CUSTOMER, mysql)).isZero();

        verify(values).get(KEY);
        verifyNoMoreInteractions(values);
        verify(mysql, never()).getAsLong();
    }

    @Test
    void fillsAnOwnedCacheEntryForFifteenSeconds() {
        when(values.setIfAbsent(eq(KEY), startsWith("loading:"), eq(Duration.ofSeconds(15)))).thenReturn(true);
        when(mysql.getAsLong()).thenReturn(2L);

        assertThat(cache.get(CUSTOMER, mysql)).isEqualTo(2);

        verify(redis).execute(any(RedisScript.class), eq(List.of(KEY)), startsWith("loading:"), eq("2"), eq("15000"));
    }

    @Test
    void usesMysqlOnRedisReadFailure() {
        when(values.get(KEY)).thenThrow(new RedisConnectionFailureException("Cache endpoint unavailable"));
        when(mysql.getAsLong()).thenReturn(3L);

        assertThat(cache.get(CUSTOMER, mysql)).isEqualTo(3);

        verify(mysql).getAsLong();
    }

    @Test
    void evictsOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            cache.evictAfterCommit(CUSTOMER);
            verify(redis, never()).delete(KEY);
            TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            verify(redis, never()).delete(KEY);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        TransactionSynchronizationManager.initSynchronization();
        try {
            cache.evictAfterCommit(CUSTOMER);
            TransactionSynchronizationUtils.triggerAfterCommit();
            verify(redis).delete(KEY);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
