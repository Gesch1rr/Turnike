package com.bilet.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.SaleWindow;
import com.bilet.common.api.ApiException;
import com.bilet.inventory.internal.SeatMapService.SeatMapPayload;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

class SeatStreamServiceTest {

    private static final Instant NOW = Instant.parse("2027-06-01T12:00:00Z");
    private static final SaleWindow OPEN =
            new SaleWindow(EventStatus.PUBLISHED, NOW.minusSeconds(60), NOW.plusSeconds(3600));

    private final CatalogApi catalogApi = mock(CatalogApi.class);
    private final SeatMapService seatMapService = mock(SeatMapService.class);
    private final SeatStreamService service = new SeatStreamService(
            catalogApi, seatMapService, Clock.fixed(NOW, ZoneOffset.UTC), JsonMapper.builder().build(),
            new SeatStreamProperties(10, Duration.ofMinutes(5), Duration.ofSeconds(15)), new SimpleMeterRegistry());

    @Test
    void INV_33_yuzden_cok_koltuk_degisince_snapshot_gelir() throws Exception {
        UUID event = eventWithSeats(101);
        FakeEmitter client = connect(event);

        when(seatMapService.getSeatMap(event)).thenReturn(map("b", 101, 100));
        publish();
        assertThat(client.next()).contains("event:seats");
        when(seatMapService.getSeatMap(event)).thenReturn(map("c", 101, 0));
        publish();
        assertThat(client.next()).contains("event:seats");
        when(seatMapService.getSeatMap(event)).thenReturn(map("d", 101, 101));
        publish();
        assertThat(client.next()).contains("event:snapshot");
    }

    @Test
    void INV_36_bir_etkinligin_hatasi_digerinin_yayinini_durdurmaz() throws Exception {
        UUID broken = eventWithSeats(1);
        UUID healthy = eventWithSeats(1);
        connect(broken);
        FakeEmitter client = connect(healthy);

        when(seatMapService.getSeatMap(broken)).thenThrow(new IllegalStateException());
        when(seatMapService.getSeatMap(healthy)).thenReturn(map("b", 1, 1));
        publish();

        assertThat(client.next()).contains("event:seats");
    }

    @Test
    void INV_36_degisiklik_kaciran_istemci_snapshot_alir() throws Exception {
        UUID event = eventWithSeats(3);
        FakeEmitter slow = connect(event);
        awaitIdle();
        slow.freeze = new CountDownLatch(1);
        when(seatMapService.getSeatMap(event)).thenReturn(map("b", 3, 1));
        publish();
        assertThat(slow.next()).contains("event:seats");

        when(seatMapService.getSeatMap(event)).thenReturn(map("c", 3, 2));
        service.runOnce(NOW);
        slow.freeze.countDown();
        when(seatMapService.getSeatMap(event)).thenReturn(map("d", 3, 3));
        publish();

        assertThat(slow.next()).contains("event:snapshot");
    }

    @Test
    void INV_36_donmus_istemci_kapanisi_bekletmez() throws Exception {
        UUID event = eventWithSeats(1);
        FakeEmitter frozen = connect(event);
        FakeEmitter healthy = connect(event);
        awaitIdle();
        frozen.freeze = new CountDownLatch(1);
        when(seatMapService.getSeatMap(event)).thenReturn(map("b", 1, 1));
        publish();
        assertThat(frozen.next()).contains("event:seats");

        assertTimeoutPreemptively(Duration.ofSeconds(2), service::close);

        assertThat(healthy.completed.await(2, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> service.open(event, new FakeEmitter())).isInstanceOf(ApiException.class);
        frozen.freeze.countDown();
        assertThat(frozen.completed.await(2, TimeUnit.SECONDS)).isTrue();
    }

    private void publish() {
        awaitIdle();
        service.runOnce(NOW);
    }

    private void awaitIdle() {
        Awaitility.await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(5)).until(service::idle);
    }

    private UUID eventWithSeats(int count) {
        UUID event = UUID.randomUUID();
        when(catalogApi.saleWindow(event)).thenReturn(OPEN);
        when(seatMapService.getSeatMap(event)).thenReturn(map("a", count, 0));
        return event;
    }

    private FakeEmitter connect(UUID event) throws Exception {
        FakeEmitter emitter = new FakeEmitter();
        service.open(event, emitter);
        assertThat(emitter.next()).contains("event:snapshot");
        return emitter;
    }

    private static SeatMapPayload map(String etag, int seats, int taken) {
        Map<Long, Boolean> availability = LongStream.rangeClosed(1, seats).boxed()
                .collect(Collectors.toMap(id -> id, id -> id > taken));
        return new SeatMapPayload(null, null, etag, availability);
    }

    private static final class FakeEmitter extends SseEmitter {
        private final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        private final CountDownLatch completed = new CountDownLatch(1);
        private final ReentrantLock writeLock = new ReentrantLock();
        private volatile CountDownLatch freeze;

        @Override
        public void send(SseEventBuilder event) {
            writeLock.lock();
            try {
                frames.add(event.build().stream().map(part -> part.getData().toString()).collect(Collectors.joining()));
                while (freeze != null && freeze.getCount() > 0) {
                    LockSupport.parkNanos(1_000_000);
                    Thread.interrupted();
                }
            } finally {
                writeLock.unlock();
            }
        }

        @Override
        public void complete() {
            writeLock.lock();
            completed.countDown();
            writeLock.unlock();
        }

        String next() throws InterruptedException {
            String frame = frames.poll(2, TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            return frame;
        }
    }
}
