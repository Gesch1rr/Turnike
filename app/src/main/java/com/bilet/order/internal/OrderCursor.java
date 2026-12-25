package com.bilet.order.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

record OrderCursor(Instant createdAt, UUID id) {

    private static final Instant MAX_CREATED_AT = Instant.parse("9999-12-31T23:59:59Z");

    static String encode(Instant createdAt, UUID id) {
        String raw = createdAt.getEpochSecond() + ":" + createdAt.getNano() + ":" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static OrderCursor decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = decoded.split(":", 3);
            if (parts.length != 3) {
                throw invalidCursor();
            }
            long seconds = Long.parseLong(parts[0]);
            int nanos = Integer.parseInt(parts[1]);
            if (nanos < 0 || nanos > 999_999_999) {
                throw invalidCursor();
            }
            Instant createdAt = Instant.ofEpochSecond(seconds, nanos);
            if (createdAt.isBefore(Instant.EPOCH) || createdAt.isAfter(MAX_CREATED_AT)) {
                throw invalidCursor();
            }
            return new OrderCursor(createdAt, UUID.fromString(parts[2]));
        } catch (IllegalArgumentException | DateTimeException ex) {
            throw invalidCursor();
        }
    }

    private static ApiException invalidCursor() {
        return new ApiException(
                ErrorCode.VALIDATION_FAILED,
                Map.of("errors", List.of(new InvalidField("cursor", "invalid cursor"))));
    }
}
