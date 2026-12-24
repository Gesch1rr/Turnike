package com.bilet.fakepsp;

import java.time.Duration;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "fake-psp")
record FakePspProperties(
        @NotBlank String webhookUrl,
        @NotBlank String webhookSecret,
        @NotNull @Valid Delays delays,
        @NotNull List<Duration> webhookRetryDelays) {

    record Delays(
            @NotNull Duration asyncOk,
            @NotNull Duration timeoutOk,
            @NotNull Duration timeoutLost,
            @NotNull Duration lateOk) {}
}
