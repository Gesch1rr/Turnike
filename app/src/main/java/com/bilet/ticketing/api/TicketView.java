package com.bilet.ticketing.api;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

public record TicketView(String code, String seatLabel, TicketStatus status, @Nullable Instant usedAt) {}
