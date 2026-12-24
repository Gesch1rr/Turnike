package com.bilet.common.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.rate-limit")
record RateLimitProperties(@DefaultValue("true") boolean enabled) {}
