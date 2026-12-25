package com.bilet.inventory.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.hold")
record HoldProperties(
        @DefaultValue("10m") Duration ttl,
        @DefaultValue("10") int maxSeatsPerRequest
) {}
