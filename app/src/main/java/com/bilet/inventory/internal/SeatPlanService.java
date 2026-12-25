package com.bilet.inventory.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import com.bilet.common.api.RetryingTransaction;
import com.bilet.inventory.internal.InventoryDtos.SeatItem;
import com.bilet.inventory.internal.InventoryDtos.SeatPlanRequest;
import com.bilet.inventory.internal.InventoryDtos.SeatPlanResponse;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class SeatPlanService {

    private final CatalogApi catalogApi;
    private final SeatPlanRepository seatPlanRepository;
    private final RetryingTransaction retryingTransaction;

    SeatPlanService(
            CatalogApi catalogApi,
            SeatPlanRepository seatPlanRepository,
            RetryingTransaction retryingTransaction
    ) {
        this.catalogApi = catalogApi;
        this.seatPlanRepository = seatPlanRepository;
        this.retryingTransaction = retryingTransaction;
    }

    SeatPlanResponse uploadPlan(UUID eventId, SeatPlanRequest request) {
        int inserted = retryingTransaction.run(ErrorCode.BUSY, () -> {
            catalogApi.lockDraft(eventId);
            List<SeatItem> seats = validatePlan(request);
            return seatPlanRepository.replaceSeats(eventId, seats);
        });
        return new SeatPlanResponse(inserted);
    }

    private static List<SeatItem> validatePlan(SeatPlanRequest request) {
        if (request == null || request.seats() == null || request.seats().isEmpty()) {
            throw new ApiException(
                    ErrorCode.SEAT_PLAN_INVALID,
                    Map.of("errors", List.of(new InvalidField("seats", "must not be empty"))));
        }
        List<SeatItem> seats = request.seats();
        List<InvalidField> errors = new ArrayList<>();
        Set<SeatKey> seen = new HashSet<>(seats.size());
        for (int i = 0; i < seats.size(); i++) {
            SeatItem item = seats.get(i);
            String prefix = "seats[" + i + "]";
            if (item == null) {
                errors.add(new InvalidField(prefix, "must not be null"));
                continue;
            }
            boolean keyValid = true;
            if (item.section() == null || item.section().isBlank()) {
                errors.add(new InvalidField(prefix + ".section", "must not be blank"));
                keyValid = false;
            }
            if (item.row() == null || item.row().isBlank()) {
                errors.add(new InvalidField(prefix + ".row", "must not be blank"));
                keyValid = false;
            }
            if (item.number() == null || item.number() <= 0) {
                errors.add(new InvalidField(prefix + ".number", "must be positive"));
                keyValid = false;
            }
            if (item.priceMinor() == null || item.priceMinor() <= 0L) {
                errors.add(new InvalidField(prefix + ".priceMinor", "must be positive"));
            }
            if (keyValid && !seen.add(new SeatKey(item.section(), item.row(), item.number()))) {
                errors.add(new InvalidField(prefix, "duplicate seat"));
            }
        }
        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.SEAT_PLAN_INVALID, Map.of("errors", List.copyOf(errors)));
        }
        return seats;
    }

    private record SeatKey(String section, String row, int number) {}
}
