package com.bilet.ticketing.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.ticketing")
record TicketingProperties(
        @DefaultValue("3h") Duration checkinOpenBefore
) {}
