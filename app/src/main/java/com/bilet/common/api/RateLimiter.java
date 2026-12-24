package com.bilet.common.api;

import java.time.Duration;

public interface RateLimiter {
    void check(String key, int limit, Duration window);
}
