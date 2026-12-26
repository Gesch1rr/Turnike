package com.bilet.payment.internal;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.refund")
record RefundProperties(
        @Positive int batchSize,
        @NotNull Duration missingRecordAfter,
        @NotEmpty List<Duration> retryDelays) {}
