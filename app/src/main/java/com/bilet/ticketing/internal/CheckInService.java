package com.bilet.ticketing.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventView;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.ticketing.api.TicketStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class CheckInService {

    private final CatalogApi catalogApi;
    private final TicketRepository ticketRepository;
    private final RetryingTransaction retryingTransaction;
    private final TicketingProperties properties;
    private final Clock clock;

    CheckInService(
            CatalogApi catalogApi,
            TicketRepository ticketRepository,
            RetryingTransaction retryingTransaction,
            TicketingProperties properties,
            Clock clock
    ) {
        this.catalogApi = catalogApi;
        this.ticketRepository = ticketRepository;
        this.retryingTransaction = retryingTransaction;
        this.properties = properties;
        this.clock = clock;
    }

    CheckInResponse checkIn(CheckInRequest request) {
        validate(request);
        Instant now = clock.instant();
        EventView event = catalogApi.get(request.eventId());
        CheckInPolicy.requireOpen(event.startsAt(), now, properties.checkinOpenBefore());

        return retryingTransaction.run(ErrorCode.BUSY, () -> {
            Optional<TicketRepository.CheckInHit> hit =
                    ticketRepository.markUsedIfValid(request.eventId(), request.code(), now);
            if (hit.isPresent()) {
                return new CheckInResponse(hit.get().seatLabel(), hit.get().usedAt());
            }
            TicketRepository.TicketLookup lookup = ticketRepository.findByCode(request.code())
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
            if (!lookup.eventId().equals(request.eventId())) {
                throw new ApiException(ErrorCode.WRONG_EVENT);
            }
            if (lookup.status() == TicketStatus.VOID) {
                throw new ApiException(ErrorCode.TICKET_VOID);
            }
            if (lookup.status() == TicketStatus.USED) {
                throw new ApiException(ErrorCode.TICKET_ALREADY_USED, Map.of("usedAt", lookup.usedAt()));
            }
            throw new ApiException(ErrorCode.BUSY);
        });
    }

    private static void validate(CheckInRequest request) {
        List<InvalidField> errors = new ArrayList<>();
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    Map.of("errors", List.of(new InvalidField("body", "required"))));
        }
        if (request.eventId() == null) {
            errors.add(new InvalidField("eventId", "required"));
        }
        if (request.code() == null || request.code().isBlank()) {
            errors.add(new InvalidField("code", "required"));
        }
        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("errors", errors));
        }
    }

    record CheckInRequest(UUID eventId, String code) {
        @Override
        public String toString() {
            return "CheckInRequest[eventId=" + eventId + ", code=***]";
        }
    }

    record CheckInResponse(String seatLabel, Instant usedAt) {}
}
