package com.bilet.inventory.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.inventory.internal.InventoryDtos.SeatMapResponse;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
class SeatMapService {

    private final CatalogApi catalogApi;
    private final SeatRepository seatRepository;
    private final Clock clock;
    private final Cache<UUID, SeatMapResponse> cache;

    SeatMapService(
            CatalogApi catalogApi,
            SeatRepository seatRepository,
            Clock clock,
            ObjectProvider<Ticker> tickerProvider,
            SeatMapProperties properties
    ) {
        this.catalogApi = catalogApi;
        this.seatRepository = seatRepository;
        this.clock = clock;
        Ticker ticker = tickerProvider.getIfAvailable(() -> () -> {
            Instant now = clock.instant();
            return now.getEpochSecond() * 1_000_000_000L + now.getNano();
        });
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(properties.cacheTtl())
                .maximumSize(10_000L)
                .ticker(ticker)
                .build();
    }

    SeatMapResponse getSeatMap(UUID eventId) {
        return cache.get(eventId, this::load);
    }

    private SeatMapResponse load(UUID eventId) {
        if (catalogApi.get(eventId).status() == EventStatus.DRAFT) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return new SeatMapResponse(seatRepository.findSeatMap(eventId, clock.instant()));
    }
}
