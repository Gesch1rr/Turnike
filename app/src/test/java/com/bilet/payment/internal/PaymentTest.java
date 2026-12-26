package com.bilet.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class PaymentTest {

    @Test
    void PAY_11a_deneme_durum_gecisleri() {
        List<PaymentAttemptStatus> incomingStatuses = List.of(
                PaymentAttemptStatus.PENDING,
                PaymentAttemptStatus.CAPTURED,
                PaymentAttemptStatus.DECLINED,
                PaymentAttemptStatus.CANCELLED);

        for (PaymentAttemptStatus incoming : incomingStatuses) {
            assertThat(PaymentStatusTransition.shouldApply(PaymentAttemptStatus.CAPTURED, incoming))
                    .as("CAPTURED + %s", incoming).isFalse();
        }

        for (PaymentAttemptStatus current : PaymentAttemptStatus.values()) {
            if (current != PaymentAttemptStatus.CAPTURED) {
                assertThat(PaymentStatusTransition.shouldApply(current, PaymentAttemptStatus.CAPTURED))
                        .as("%s + CAPTURED", current).isTrue();
            }
        }

        for (PaymentAttemptStatus current : List.of(PaymentAttemptStatus.DECLINED, PaymentAttemptStatus.CANCELLED)) {
            for (PaymentAttemptStatus incoming : List.of(
                    PaymentAttemptStatus.PENDING, PaymentAttemptStatus.DECLINED, PaymentAttemptStatus.CANCELLED)) {
                assertThat(PaymentStatusTransition.shouldApply(current, incoming))
                        .as("%s + %s", current, incoming).isFalse();
            }
        }

        for (PaymentAttemptStatus incoming : incomingStatuses) {
            assertThat(PaymentStatusTransition.shouldApply(PaymentAttemptStatus.INITIATED, incoming))
                    .as("INITIATED + %s", incoming).isTrue();
        }

        assertThat(PaymentStatusTransition.shouldApply(PaymentAttemptStatus.PENDING, PaymentAttemptStatus.PENDING))
                .isFalse();
        assertThat(PaymentStatusTransition.shouldApply(PaymentAttemptStatus.PENDING, PaymentAttemptStatus.CAPTURED))
                .isTrue();
        assertThat(PaymentStatusTransition.shouldApply(PaymentAttemptStatus.PENDING, PaymentAttemptStatus.DECLINED))
                .isTrue();
        assertThat(PaymentStatusTransition.shouldApply(PaymentAttemptStatus.PENDING, PaymentAttemptStatus.CANCELLED))
                .isTrue();
    }

    @Test
    void PAY_24a_iade_tekrar_takvimi() {
        List<Duration> delays = List.of(
                Duration.ofMinutes(1),
                Duration.ofMinutes(5),
                Duration.ofMinutes(15),
                Duration.ofHours(1),
                Duration.ofHours(6),
                Duration.ofHours(6));

        assertThat(RefundRetrySchedule.delayForAttempt(1, delays)).isEqualTo(Duration.ofMinutes(1));
        assertThat(RefundRetrySchedule.delayForAttempt(2, delays)).isEqualTo(Duration.ofMinutes(5));
        assertThat(RefundRetrySchedule.delayForAttempt(3, delays)).isEqualTo(Duration.ofMinutes(15));
        assertThat(RefundRetrySchedule.delayForAttempt(4, delays)).isEqualTo(Duration.ofHours(1));
        assertThat(RefundRetrySchedule.delayForAttempt(5, delays)).isEqualTo(Duration.ofHours(6));
        assertThat(RefundRetrySchedule.delayForAttempt(6, delays)).isEqualTo(Duration.ofHours(6));

        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThat(RefundRetrySchedule.shouldMarkManualReview(attempt, delays))
                    .as("attempt=%d", attempt).isFalse();
        }
        assertThat(RefundRetrySchedule.shouldMarkManualReview(6, delays)).isTrue();
    }

    @Test
    void PAY_28a_kart_tokeninin_ozeti() throws Exception {
        String hash = CardTokenHasher.sha256("tok_ok");
        byte[] expectedDigest = MessageDigest.getInstance("SHA-256")
                .digest("tok_ok".getBytes(StandardCharsets.UTF_8));
        String expectedHex = HexFormat.of().formatHex(expectedDigest);
        assertThat(hash).matches("^[0-9a-f]{64}$");
        assertThat(hash).isEqualTo(expectedHex);
        assertThat(CardTokenHasher.sha256("tok_other")).isNotEqualTo(hash);

        StartPaymentRequest request = new StartPaymentRequest("tok_ok");
        assertThat(request.toString()).doesNotContain("tok_ok");
    }

    @Test
    void webhook_secret_bos_olunca_uygulama_acilmaz() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropsConfig.class)
                .withPropertyValues(
                        "app.payment.psp-base-url=http://localhost:8090",
                        "app.payment.psp-connect-timeout=1s",
                        "app.payment.psp-read-timeout=3s",
                        "app.payment.max-concurrent-psp-calls=50",
                        "app.payment.max-attempts-per-order=5",
                        "app.payment.webhook-secret=",
                        "app.payment.webhook-timestamp-tolerance=5m",
                        "app.payment.deadline-grace=30s",
                        "app.payment.deadline-max-wait=2m",
                        "app.payment.psp-batch-size=10",
                        "app.payment.reconcile-unknown-cancel-after=30s",
                        "app.payment.reconcile-needs-review-after=24h",
                        "app.payment.reconcile-review-interval=24h",
                        "app.payment.reconcile-retry-delays[0]=10s")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(PaymentProperties.class)
    static class PropsConfig {}
}
