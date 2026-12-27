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
import com.bilet.inventory.internal.SeatMapService.SeatMapPayload;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

        SeatMapPayload first = service.getSeatMap(eventId);
        nanos.addAndGet(Duration.ofMillis(999).toNanos());
        SeatMapPayload second = service.getSeatMap(eventId);
        nanos.addAndGet(Duration.ofMillis(1).toNanos());
        SeatMapPayload refreshed = service.getSeatMap(eventId);

        assertThat(second).isSameAs(first);
        assertThat(new String(first.json())).contains("\"available\":true");
        assertThat(new String(refreshed.json())).contains("\"available\":false");
        assertThat(first.availability()).containsEntry(1L, true);
        assertThat(refreshed.availability()).containsEntry(1L, false);
    }

    @Test
    void INV_31b_bes_bin_koltuklu_harita_gzip_ile_dortte_birin_altina_iner() {
        UUID eventId = UUID.randomUUID();
        CatalogApi catalog = mock(CatalogApi.class);
        SeatRepository seats = mock(SeatRepository.class);
        when(catalog.get(eventId)).thenReturn(
                new EventView(eventId, "Konser", "Salon", NOW, 6, EventStatus.PUBLISHED));
        when(seats.findSeatMap(eq(eventId), any())).thenReturn(IntStream.range(0, 5_000)
                .mapToObj(i -> new SeatMapItem(i + 1L, "A", String.valueOf(i / 50 + 1), i % 50 + 1, 10_000L, true))
                .toList());
        SeatMapPayload map = new SeatMapService(catalog, seats, Clock.fixed(NOW, ZoneOffset.UTC),
                JsonMapper.builder().build(), new StaticListableBeanFactory().getBeanProvider(Ticker.class),
                new SeatMapProperties(Duration.ofSeconds(1))).getSeatMap(eventId);

        assertThat(map.gzip().length * 4).isLessThan(map.json().length);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            gzip            | true
            GZIP            | true
            br, gzip        | true
            gzip; q=0.5, br | true
            gzip;q=0        | false
            gzip;q=0.0, br  | false
            br              | false
            ''              | false
            """)
    void INV_31c_accept_encoding_basligi_okunur(String header, boolean gzip) {
        assertThat(InventoryController.acceptsGzip(header)).isEqualTo(gzip);
    }
}
