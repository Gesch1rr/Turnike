package com.bilet.catalog.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.catalog")
record CatalogProperties(
        @DefaultValue("6") int defaultMaxSeatsPerUser,
        @DefaultValue("10") int maxSeatsPerUserLimit,
        @DefaultValue("1s") Duration saleWindowCacheTtl
) {}
