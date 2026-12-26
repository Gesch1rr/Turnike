package com.bilet.payment.internal;

import com.bilet.order.api.RefundReason;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
class PaymentMetrics {

    private final MeterRegistry registry;

    PaymentMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void attemptStatusChanged(PaymentAttemptStatus status) {
        registry.counter("payment.attempt", "status", status.name()).increment();
    }

    void paymentNeedsReview() {
        registry.counter("payment.needs_review").increment();
    }

    void refundCreated(RefundReason reason) {
        registry.counter("refund.created", "reason", reason.name()).increment();
    }

    void refundManualReview() {
        registry.counter("refund.manual_review").increment();
    }

    void invariantViolation() {
        registry.counter("invariant.violation").increment();
    }

    void jobFailed(String jobName) {
        registry.counter("job.failed", "job", jobName).increment();
    }
}
