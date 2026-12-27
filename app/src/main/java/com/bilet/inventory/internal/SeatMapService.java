package com.bilet.inventory.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.inventory.internal.InventoryDtos.SeatMapItem;
import com.bilet.inventory.internal.InventoryDtos.SeatMapResponse;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
class SeatMapService {

    record SeatMapPayload(byte[] json, byte[] gzip, String etag, Map<Long, Boolean> availability) {
    }

    private final CatalogApi catalogApi;
    private final SeatRepository seatRepository;
    private final Clock clock;
    private final JsonMapper jsonMapper;
    private final Cache<UUID, SeatMapPayload> cache;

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

    SeatMapPayload getSeatMap(UUID eventId) {
        return cache.get(eventId, this::load);
    }

    private SeatMapPayload load(UUID eventId) {
        if (catalogApi.get(eventId).status() == EventStatus.DRAFT) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        List<SeatMapItem> seats = seatRepository.findSeatMap(eventId, clock.instant());
        byte[] json = jsonMapper.writeValueAsBytes(new SeatMapResponse(seats));
        ByteArrayOutputStream gzip = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gzip)) {
            out.write(json);
            out.finish();
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(json);
            return new SeatMapPayload(json, gzip.toByteArray(),
                    "W/\"" + HexFormat.of().formatHex(hash, 0, 16) + "\"",
                    seats.stream().collect(Collectors.toMap(SeatMapItem::id, SeatMapItem::available)));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
