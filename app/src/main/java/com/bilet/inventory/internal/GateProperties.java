package com.bilet.inventory.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.gate")
record GateProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("5s") Duration ttl
) {}
