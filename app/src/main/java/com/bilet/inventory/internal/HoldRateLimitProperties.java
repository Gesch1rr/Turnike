package com.bilet.inventory.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.rate-limit.hold")
record HoldRateLimitProperties(
        @DefaultValue("10") int limit,
        @DefaultValue("10s") Duration window
) {}
