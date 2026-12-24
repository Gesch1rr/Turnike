package com.bilet.common.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.clock")
record ClockProperties(@DefaultValue("0s") Duration offset) {}
