package com.bilet.ticketing.api;

import java.time.Instant;

public record TicketView(String code, String seatLabel, TicketStatus status, Instant usedAt) {}
