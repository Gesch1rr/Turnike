package com.bilet.order.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.order")
record OrderProperties(
        @DefaultValue("5m") Duration minPaymentWindow,
        @DefaultValue("24h") Duration refundCutoff
) {}
