package com.bilet.inventory.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.seat-stream")
record SeatStreamProperties(
        @DefaultValue("5000") int maxConnections,
        @DefaultValue("5m") Duration timeout,
        @DefaultValue("15s") Duration pingInterval
) {}
