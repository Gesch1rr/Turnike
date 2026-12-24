package com.bilet.ticketing.api;

public record TicketLine(long orderItemId, long seatId, String seatLabel) {}
