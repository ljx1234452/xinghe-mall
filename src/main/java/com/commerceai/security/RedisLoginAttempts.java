package com.commerceai.security;

import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Component
@Profile("redis-session")
class RedisLoginAttempts {
    private static final String PREFIX = "xinghe-mall:login-attempts:";
    private static final String LIMIT = "5";
    private static final String WINDOW_MS = Long.toString(Duration.ofMinutes(10).toMillis());
    private static final String WAIT = "wait:";
    private static final RedisScript<String> RESERVE = RedisScript.of("""
            local window = redis.call('HGET', KEYS[1], 'window')
            if not window then
                redis.call('HSET', KEYS[1], 'window', ARGV[1], 'attempts', 1)
                redis.call('PEXPIRE', KEYS[1], ARGV[3])
                return ARGV[1]
            end
            local attempts = tonumber(redis.call('HGET', KEYS[1], 'attempts'))
            if attempts >= tonumber(ARGV[2]) then
                local remaining = redis.call('PTTL', KEYS[1])
                return 'wait:' .. math.max(1, math.ceil(remaining / 1000))
            end
            redis.call('HINCRBY', KEYS[1], 'attempts', 1)
            return window
            """, String.class);
    private static final RedisScript<Long> CLEAR = RedisScript.of("""
            if redis.call('HGET', KEYS[1], 'window') == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;

    RedisLoginAttempts(StringRedisTemplate redis) {
        this.redis = redis;
    }

    Attempt reserve(String entrance, String username, String ip) {
        String account = username == null ? "" : username.trim().strip().toLowerCase(Locale.ROOT);
        String key = PREFIX + entrance + ":" + hash(ip + "\n" + account);
        String result = redis.execute(RESERVE, List.of(key), UUID.randomUUID().toString(), LIMIT, WINDOW_MS);
        if (result == null) throw new DataAccessResourceFailureException("Missing login limit result");
        if (result.startsWith(WAIT)) return new Attempt(key, null, Long.parseLong(result.substring(WAIT.length())));
        return new Attempt(key, result, 0);
    }

    void clear(Attempt attempt) {
        // A slow login must not clear a newer window created after a timeout or another success.
        redis.execute(CLEAR, List.of(attempt.key()), attempt.window());
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    record Attempt(String key, String window, long retryAfterSeconds) {}
}
