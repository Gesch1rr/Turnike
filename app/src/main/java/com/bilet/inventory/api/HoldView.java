package com.bilet.inventory.api;

import java.time.Instant;
import java.util.UUID;

public record HoldView(UUID id, UUID eventId, UUID userId, HoldStatus status, Instant expiresAt, int seatCount) {}
