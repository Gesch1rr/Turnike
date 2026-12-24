package com.bilet.catalog.api;

import java.time.Instant;
import java.util.UUID;

public record EventView(UUID id, String name, String venueName, Instant startsAt,
                        int maxSeatsPerUser, EventStatus status) {}
