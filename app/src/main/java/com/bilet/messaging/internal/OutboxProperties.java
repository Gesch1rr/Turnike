package com.bilet.messaging.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.outbox")
record OutboxProperties(
        @DefaultValue("30s") Duration retryDelay,
        @DefaultValue("100") int batchSize,
        @DefaultValue("7d") Duration retention,
        @DefaultValue("14d") Duration processedMessageRetention,
        @DefaultValue("1000") int cleanupBatchSize) {}
