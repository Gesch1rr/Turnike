package com.bilet.common.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
class LocalRateLimiter {
    private static final long MAX_KEYS = 100_000L;
    private static final Duration EXPIRE_AFTER_ACCESS = Duration.ofMinutes(10);

    private record Window(long startMs, int count) {}

    private final Clock clock;
    private final Cache<String, Window> windows;

    LocalRateLimiter(Clock clock) {
        this.clock = clock;
        Ticker ticker = () -> {
            Instant now = clock.instant();
            return now.getEpochSecond() * 1_000_000_000L + now.getNano();
        };
        this.windows = Caffeine.newBuilder()
                .maximumSize(MAX_KEYS)
                .expireAfterAccess(EXPIRE_AFTER_ACCESS)
                .ticker(ticker)
                .build();
    }

    void check(String key, int limit, Duration window) {
        long now = clock.millis();
        long windowMs = window.toMillis();
        Window current = windows.asMap().compute(key, (k, last) ->
                last == null || now - last.startMs() >= windowMs
                        ? new Window(now, 1)
                        : new Window(last.startMs(), last.count() + 1));
        if (current.count() > limit) {
            rejectIfExceeded(current.startMs() + windowMs - now);
        }
    }

    static void rejectIfExceeded(Long remainingMs) {
        if (remainingMs != null && remainingMs > 0L) {
            long retryAfterSeconds = Math.max(1L, (remainingMs + 999L) / 1000L);
            throw new ApiException(ErrorCode.RATE_LIMITED, Duration.ofSeconds(retryAfterSeconds));
        }
    }
}
