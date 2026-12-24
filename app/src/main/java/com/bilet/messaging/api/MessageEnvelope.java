package com.bilet.messaging.api;

import java.time.Instant;
import java.util.UUID;

public record MessageEnvelope<T>(UUID id, String type, Instant occurredAt, T payload) {}
