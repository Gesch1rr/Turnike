package com.bilet.catalog.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

final class EventValidator {

    private static final int MAX_NAME_LENGTH = 200;
    private static final int DEFAULT_PAGE_LIMIT = 20;
    private static final int MAX_PAGE_LIMIT = 100;

    private EventValidator() {}

    static ValidatedEvent validate(
            EventRequest req,
            Instant now,
            CatalogProperties properties
    ) {
        List<InvalidField> errors = new ArrayList<>();
        String name = req.name() == null ? "" : req.name().trim();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            errors.add(new InvalidField("name", "must be between 1 and 200 characters"));
        }
        String venueName = req.venueName() == null ? "" : req.venueName().trim();
        if (venueName.isEmpty() || venueName.length() > MAX_NAME_LENGTH) {
            errors.add(new InvalidField("venueName", "must be between 1 and 200 characters"));
        }
        if (req.startsAt() == null) {
            errors.add(new InvalidField("startsAt", "required"));
        } else if (!req.startsAt().isAfter(now)) {
            errors.add(new InvalidField("startsAt", "must be in the future"));
        }
        if (req.salesOpenAt() == null) {
            errors.add(new InvalidField("salesOpenAt", "required"));
        }
        if (req.salesCloseAt() == null) {
            errors.add(new InvalidField("salesCloseAt", "required"));
        }
        if (req.salesOpenAt() != null && req.salesCloseAt() != null
                && !req.salesOpenAt().isBefore(req.salesCloseAt())) {
            errors.add(new InvalidField("salesOpenAt", "must be before salesCloseAt"));
        }
        if (req.salesCloseAt() != null && req.startsAt() != null
                && req.salesCloseAt().isAfter(req.startsAt())) {
            errors.add(new InvalidField("salesCloseAt", "must not be after startsAt"));
        }
        int maxSeats = req.maxSeatsPerUser() == null
                ? properties.defaultMaxSeatsPerUser()
                : req.maxSeatsPerUser();
        if (maxSeats < 1 || maxSeats > properties.maxSeatsPerUserLimit()) {
            errors.add(new InvalidField("maxSeatsPerUser", "out of allowed range"));
        }
        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("errors", List.copyOf(errors)));
        }
        return new ValidatedEvent(name, venueName, req.startsAt(), req.salesOpenAt(), req.salesCloseAt(), maxSeats);
    }

    static int validateLimit(Integer limit) {
        int resolved = limit == null ? DEFAULT_PAGE_LIMIT : limit;
        if (resolved < 1 || resolved > MAX_PAGE_LIMIT) {
            throw new ApiException(
                    ErrorCode.VALIDATION_FAILED,
                    Map.of("errors", List.of(new InvalidField("limit", "must be between 1 and 100")))
            );
        }
        return resolved;
    }

    record EventRequest(
            String name,
            String venueName,
            Instant startsAt,
            Instant salesOpenAt,
            Instant salesCloseAt,
            @Nullable Integer maxSeatsPerUser
    ) {}

    record ValidatedEvent(
            String name,
            String venueName,
            Instant startsAt,
            Instant salesOpenAt,
            Instant salesCloseAt,
            int maxSeatsPerUser
    ) {}
}
