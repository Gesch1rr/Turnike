package com.bilet.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.EventView;
import com.bilet.inventory.internal.InventoryDtos.SeatMapItem;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.json.JsonMapper;

class SeatMapServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    void INV_21_harita_json_u_onbellek_suresince_bir_kez_uretilir() {
        UUID eventId = UUID.randomUUID();
        CatalogApi catalog = mock(CatalogApi.class);
        SeatRepository seats = mock(SeatRepository.class);
        AtomicLong nanos = new AtomicLong();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("ticker", (Ticker) nanos::get);
        when(catalog.get(eventId)).thenReturn(
                new EventView(eventId, "Konser", "Salon", NOW, 6, EventStatus.PUBLISHED));
        when(seats.findSeatMap(eq(eventId), any()))
                .thenReturn(List.of(new SeatMapItem(1L, "A", "1", 1, 10_000L, true)))
                .thenReturn(List.of(new SeatMapItem(1L, "A", "1", 1, 10_000L, false)));
        SeatMapService service = new SeatMapService(catalog, seats, Clock.fixed(NOW, ZoneOffset.UTC),
                JsonMapper.builder().build(), beans.getBeanProvider(Ticker.class),
                new SeatMapProperties(Duration.ofSeconds(1)));

        byte[] first = service.getSeatMapJson(eventId);
        nanos.addAndGet(Duration.ofMillis(999).toNanos());
        byte[] second = service.getSeatMapJson(eventId);
        nanos.addAndGet(Duration.ofMillis(1).toNanos());
        byte[] refreshed = service.getSeatMapJson(eventId);

        assertThat(second).isSameAs(first);
        assertThat(new String(first)).contains("\"available\":true");
        assertThat(new String(refreshed)).contains("\"available\":false");
    }
}
