package com.bilet.order.api;

import java.time.Instant;
import java.util.UUID;

public record OverdueOrder(UUID id, Instant paymentDeadline) {}
