package com.bilet.inventory.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventView;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import com.bilet.common.api.RateLimiter;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.inventory.api.HeldSeat;
import com.bilet.inventory.api.HoldStatus;
import com.bilet.inventory.api.HoldView;
import com.bilet.inventory.internal.InventoryDtos.CreateHoldRequest;
import com.bilet.inventory.internal.InventoryDtos.HoldResponse;
import com.bilet.inventory.internal.InventoryDtos.HoldSeatItem;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
class HoldService {

    private final CatalogApi catalogApi;
    private final SeatRepository seatRepository;
    private final HoldRepository holdRepository;
    private final RetryingTransaction retryingTransaction;
    private final RateLimiter rateLimiter;
    private final SeatGate seatGate;
    private final Clock clock;
    private final HoldProperties holdProperties;
    private final HoldRateLimitProperties rateLimitProperties;
    private final MeterRegistry meterRegistry;
    private final Counter holdCreated;
    private final Timer holdCreatedDuration;
    private final Timer holdRejectedDuration;

    HoldService(
            CatalogApi catalogApi,
            SeatRepository seatRepository,
            HoldRepository holdRepository,
            RetryingTransaction retryingTransaction,
            RateLimiter rateLimiter,
            SeatGate seatGate,
            Clock clock,
            HoldProperties holdProperties,
            HoldRateLimitProperties rateLimitProperties,
            MeterRegistry meterRegistry
    ) {
        this.catalogApi = catalogApi;
        this.seatRepository = seatRepository;
        this.holdRepository = holdRepository;
        this.retryingTransaction = retryingTransaction;
        this.rateLimiter = rateLimiter;
        this.seatGate = seatGate;
        this.clock = clock;
        this.holdProperties = holdProperties;
        this.rateLimitProperties = rateLimitProperties;
        this.meterRegistry = meterRegistry;
        this.holdCreated = meterRegistry.counter("hold.created");
        this.holdCreatedDuration = Timer.builder("hold.duration")
                .tag("outcome", "created")
                .publishPercentileHistogram()
                .register(meterRegistry);
        this.holdRejectedDuration = Timer.builder("hold.duration")
                .tag("outcome", "rejected")
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    CreateHoldResult createHold(UUID userId, UUID eventId, CreateHoldRequest request) {
        Timer.Sample sample = Timer.start(meterRegistry);
        Timer duration = holdRejectedDuration;
        try {
            List<Long> sortedSeatIds = validateSeatIds(request);
            if (!catalogApi.saleWindow(eventId).isOpenAt(clock.instant())) {
                throw new ApiException(ErrorCode.EVENT_NOT_ON_SALE);
            }
            rateLimiter.check("hold:" + userId, rateLimitProperties.limit(), rateLimitProperties.window());
            boolean gateAcquired = seatGate.acquire(eventId, sortedSeatIds, userId);
            try {
                Instant now = clock.instant();
                CreateHoldResult result = attemptCreateHold(userId, eventId, sortedSeatIds, now, true);
                if (result.created()) {
                    holdCreated.increment();
                }
                duration = holdCreatedDuration;
                return result;
            } catch (RuntimeException ex) {
                if (gateAcquired) {
                    seatGate.release(eventId, sortedSeatIds, userId);
                }
                throw ex;
            }
        } catch (ApiException ex) {
            meterRegistry.counter("hold.rejected", "code", ex.code().name()).increment();
            throw ex;
        } finally {
            sample.stop(duration);
        }
    }

    HoldResponse getHold(UUID userId, UUID holdId) {
        HoldView hold = holdRepository.findHoldForUser(holdId, userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        List<HeldSeat> seats = seatRepository.findSeatsByHold(holdId);
        return toResponse(hold, seats, clock.instant());
    }

    void releaseHold(UUID userId, UUID holdId) {
        Instant now = clock.instant();
        ReleasedHold released = retryingTransaction.run(ErrorCode.BUSY, () -> {
            HoldView hold = holdRepository.lockHoldForUser(holdId, userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
            if (hold.status() == HoldStatus.CHECKED_OUT || hold.status() == HoldStatus.CONSUMED) {
                throw new ApiException(ErrorCode.HOLD_IN_CHECKOUT);
            }
            if (hold.status() == HoldStatus.ACTIVE) {
                holdRepository.markHoldStatus(holdId, HoldStatus.RELEASED, now);
                List<Long> releasedSeatIds = seatRepository.releaseHeldSeatsReturningIds(holdId);
                return new ReleasedHold(hold.eventId(), releasedSeatIds);
            }
            return null;
        });
        if (released != null && !released.seatIds().isEmpty()) {
            seatGate.release(released.eventId(), released.seatIds(), userId);
        }
    }

    private CreateHoldResult attemptCreateHold(
            UUID userId,
            UUID eventId,
            List<Long> sortedSeatIds,
            Instant now,
            boolean allowRetry
    ) {
        CreateHoldResult result = retryingTransaction.run(ErrorCode.SEAT_CONTENDED, () -> {
            EventView event = catalogApi.requireOnSale(eventId, now);
            for (UUID oldHoldId : holdRepository.expireUserActiveHolds(userId, eventId, now)) {
                seatRepository.releaseHeldSeats(oldHoldId);
            }
            UUID newHoldId = UUID.randomUUID();
            Instant expiresAt = now.plus(holdProperties.ttl());
            Optional<UUID> inserted = holdRepository.insertHoldIfNoLive(
                    newHoldId, eventId, userId, sortedSeatIds.size(), expiresAt, now);
            if (inserted.isEmpty()) {
                Optional<HoldView> liveOpt = holdRepository.findLiveHold(userId, eventId);
                if (liveOpt.isEmpty()) {
                    return null;
                }
                HoldView live = liveOpt.get();
                if (live.status() == HoldStatus.ACTIVE && live.expiresAt().isAfter(now)) {
                    List<HeldSeat> heldSeats = seatRepository.findHeldSeatsByHold(live.id());
                    List<Long> heldIds = heldSeats.stream().map(HeldSeat::seatId).toList();
                    if (heldIds.equals(sortedSeatIds)) {
                        return new CreateHoldResult(toResponse(live, heldSeats, now), false);
                    }
                }
                throw new ApiException(ErrorCode.ACTIVE_HOLD_EXISTS, Map.of("holdId", live.id()));
            }
            int sold = seatRepository.countSoldSeats(eventId, userId);
            if (sold + sortedSeatIds.size() > event.maxSeatsPerUser()) {
                throw new ApiException(ErrorCode.SEAT_LIMIT_EXCEEDED);
            }
            List<HeldSeat> claimed = seatRepository.claimSeats(eventId, sortedSeatIds, newHoldId, userId, expiresAt, now);
            if (claimed.size() < sortedSeatIds.size()) {
                List<Long> existing = seatRepository.findExistingSeatIds(eventId, sortedSeatIds);
                if (existing.size() < sortedSeatIds.size()) {
                    throw new ApiException(ErrorCode.SEAT_NOT_IN_EVENT);
                }
                Set<Long> claimedIds = claimed.stream().map(HeldSeat::seatId).collect(Collectors.toSet());
                List<Long> unavailable = sortedSeatIds.stream().filter(id -> !claimedIds.contains(id)).toList();
                throw new ApiException(ErrorCode.SEAT_UNAVAILABLE, Map.of("seatIds", unavailable));
            }
            HoldView created = new HoldView(newHoldId, eventId, userId, HoldStatus.ACTIVE, expiresAt, sortedSeatIds.size());
            return new CreateHoldResult(toResponse(created, claimed, now), true);
        });
        if (result == null) {
            if (allowRetry) {
                return attemptCreateHold(userId, eventId, sortedSeatIds, now, false);
            }
            throw new ApiException(ErrorCode.SEAT_CONTENDED);
        }
        return result;
    }

    private List<Long> validateSeatIds(CreateHoldRequest request) {
        if (request == null || request.seatIds() == null || request.seatIds().isEmpty()) {
            throw validationError("seatIds", "must not be empty");
        }
        List<Long> raw = request.seatIds();
        if (raw.size() > holdProperties.maxSeatsPerRequest()) {
            throw validationError("seatIds", "too many seats");
        }
        Set<Long> unique = new HashSet<>(raw.size());
        for (Long id : raw) {
            if (id == null || id <= 0L) {
                throw validationError("seatIds", "must contain positive ids");
            }
            if (!unique.add(id)) {
                throw validationError("seatIds", "must not contain duplicates");
            }
        }
        List<Long> sorted = new ArrayList<>(unique);
        sorted.sort(Comparator.naturalOrder());
        return List.copyOf(sorted);
    }

    private static ApiException validationError(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("errors", List.of(new InvalidField(field, message))));
    }

    private static HoldResponse toResponse(HoldView hold, List<HeldSeat> seats, Instant now) {
        HoldStatus effectiveStatus = (hold.status() == HoldStatus.ACTIVE && !hold.expiresAt().isAfter(now))
                ? HoldStatus.EXPIRED
                : hold.status();
        long remaining = (effectiveStatus == HoldStatus.ACTIVE || effectiveStatus == HoldStatus.CHECKED_OUT)
                ? Math.max(0L, Duration.between(now, hold.expiresAt()).toSeconds())
                : 0L;
        List<HoldSeatItem> items = seats.stream()
                .map(s -> new HoldSeatItem(s.seatId(), s.label(), s.priceMinor()))
                .toList();
        return new HoldResponse(hold.id(), hold.eventId(), effectiveStatus, hold.expiresAt(), remaining, items);
    }

    record CreateHoldResult(HoldResponse response, boolean created) {}

    private record ReleasedHold(UUID eventId, List<Long> seatIds) {}
}
