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
import tools.jackson.databind.json.JsonMapper;

@Service
class SeatMapService {

    private final CatalogApi catalogApi;
    private final SeatRepository seatRepository;
    private final Clock clock;
    private final JsonMapper jsonMapper;
    private final Cache<UUID, byte[]> cache;

    SeatMapService(
            CatalogApi catalogApi,
            SeatRepository seatRepository,
            Clock clock,
            JsonMapper jsonMapper,
            ObjectProvider<Ticker> tickerProvider,
            SeatMapProperties properties
    ) {
        this.catalogApi = catalogApi;
        this.seatRepository = seatRepository;
        this.clock = clock;
        this.jsonMapper = jsonMapper;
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

    byte[] getSeatMapJson(UUID eventId) {
        return cache.get(eventId, this::load);
    }

    private byte[] load(UUID eventId) {
        if (catalogApi.get(eventId).status() == EventStatus.DRAFT) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        return jsonMapper.writeValueAsBytes(new SeatMapResponse(seatRepository.findSeatMap(eventId, clock.instant())));
    }
}
