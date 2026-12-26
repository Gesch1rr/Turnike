package com.bilet.e2e;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

record SeatedEvent(UUID id, String name, List<Long> seatIds) {

    static final int SEAT_COUNT = 12;
    static final long SEAT_PRICE = 10_000;

    List<Long> seats(int... numbers) {
        return IntStream.of(numbers).mapToObj(number -> seatIds.get(number - 1)).toList();
    }
}
