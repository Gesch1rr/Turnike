package com.bilet.payment.internal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.payment")
record PaymentProperties(
        @NotBlank String pspBaseUrl,
        @NotNull Duration pspConnectTimeout,
        @NotNull Duration pspReadTimeout,
        @Positive int maxConcurrentPspCalls,
        @Positive int maxAttemptsPerOrder,
        @NotBlank String webhookSecret,
        @NotNull Duration webhookTimestampTolerance,
        @NotNull Duration deadlineGrace,
        @NotNull Duration deadlineMaxWait,
        @Positive int pspBatchSize,
        @NotNull Duration reconcileUnknownCancelAfter,
        @NotNull Duration reconcileNeedsReviewAfter,
        @NotNull Duration reconcileReviewInterval,
        @NotEmpty List<Duration> reconcileRetryDelays) {}
