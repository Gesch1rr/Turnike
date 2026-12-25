package com.bilet.inventory.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.seat-map")
record SeatMapProperties(@DefaultValue("1s") Duration cacheTtl) {}
