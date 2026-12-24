package com.bilet.order.api;

import java.time.Instant;
import java.util.UUID;

public record OrderView(UUID id, UUID userId, UUID eventId, OrderStatus status, long totalMinor,
                        Instant paymentDeadline, UUID paidAttemptId) {}
