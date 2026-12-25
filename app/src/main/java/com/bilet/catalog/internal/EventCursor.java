package com.bilet.catalog.internal;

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

record EventCursor(Instant startsAt, UUID id) {

    private static final Instant MAX_STARTS_AT = Instant.parse("9999-12-31T23:59:59Z");

    static String encode(Instant startsAt, UUID id) {
        String raw = startsAt.getEpochSecond() + ":" + startsAt.getNano() + ":" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static EventCursor decode(String cursor) {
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
            Instant startsAt = Instant.ofEpochSecond(seconds, nanos);
            if (startsAt.isBefore(Instant.EPOCH) || startsAt.isAfter(MAX_STARTS_AT)) {
                throw invalidCursor();
            }
            return new EventCursor(startsAt, UUID.fromString(parts[2]));
        } catch (IllegalArgumentException | DateTimeException ex) {
            throw invalidCursor();
        }
    }

    private static ApiException invalidCursor() {
        return new ApiException(
                ErrorCode.VALIDATION_FAILED,
                Map.of("errors", List.of(new InvalidField("cursor", "invalid cursor")))
        );
    }
}
