package com.bilet.order.api;

import java.util.UUID;

public record RefundCandidate(UUID orderId, UUID attemptId, long amountMinor, RefundReason reason) {}
