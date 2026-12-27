package com.bilet.common.internal;

import com.bilet.common.api.RateLimiter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
class RedisRateLimiter implements RateLimiter {
    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);
    private static final String KEY_PREFIX = "rate:";
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('INCR', KEYS[1])
            local window = tonumber(ARGV[1])
            if current == 1 then
              redis.call('PEXPIRE', KEYS[1], window)
            end
            local ttl = redis.call('PTTL', KEYS[1])
            if ttl < 0 then
              redis.call('PEXPIRE', KEYS[1], window)
              ttl = window
            end
            if current > tonumber(ARGV[2]) then
              return math.max(1, ttl)
            end
            return 0
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final Counter fallback;
    private final RateLimitProperties properties;
    private final LocalRateLimiter localRateLimiter;

    RedisRateLimiter(
            StringRedisTemplate redisTemplate,
            MeterRegistry meterRegistry,
            RateLimitProperties properties,
            LocalRateLimiter localRateLimiter
    ) {
        this.redisTemplate = redisTemplate;
        this.fallback = meterRegistry.counter("ratelimit.fallback");
        this.properties = properties;
        this.localRateLimiter = localRateLimiter;
    }

    @Override
    public void check(String key, int limit, Duration window) {
        if (!properties.enabled()) {
            return;
        }
        long windowMs = Math.max(1L, window.toMillis());
        Long remainingMs;
        try {
            remainingMs = redisTemplate.execute(
                    SCRIPT,
                    List.of(KEY_PREFIX + key),
                    Long.toString(windowMs),
                    Integer.toString(limit)
            );
        } catch (RuntimeException ex) {
            fallback.increment();
            log.warn("Rate limiter fallback: {}", ex.getClass().getSimpleName());
            localRateLimiter.check(key, limit, window);
            return;
        }
        LocalRateLimiter.rejectIfExceeded(remainingMs);
    }
}
