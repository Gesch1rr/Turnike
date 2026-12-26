package com.bilet.common.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.redis")
record RedisReconnectProperties(@DefaultValue("1s") Duration reconnectInterval) {}
