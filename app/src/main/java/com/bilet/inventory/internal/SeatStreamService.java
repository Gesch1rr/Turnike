package com.bilet.inventory.internal;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.SaleWindow;
import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.inventory.internal.SeatMapService.SeatMapPayload;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder;
import tools.jackson.databind.json.JsonMapper;

@Service
class SeatStreamService {

    private static final Logger log = LoggerFactory.getLogger(SeatStreamService.class);
    private static final int MAX_CHANGES = 100;

    private final CatalogApi catalogApi;
    private final SeatMapService seatMapService;
    private final Clock clock;
    private final JsonMapper jsonMapper;
    private final SeatStreamProperties properties;
    private final Counter jobFailed;
    private final Semaphore slots;
    private final Set<SeatStreamClient> clients = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SeatMapPayload> lastMaps = new ConcurrentHashMap<>();
    private final ExecutorService sender = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean closing;

    SeatStreamService(CatalogApi catalogApi, SeatMapService seatMapService, Clock clock, JsonMapper jsonMapper,
            SeatStreamProperties properties, MeterRegistry meterRegistry) {
        this.catalogApi = catalogApi;
        this.seatMapService = seatMapService;
        this.clock = clock;
        this.jsonMapper = jsonMapper;
        this.properties = properties;
        this.slots = new Semaphore(properties.maxConnections());
        this.jobFailed = meterRegistry.counter("job.failed", "job", "SeatStreamService");
        Gauge.builder("seat.stream.connections", clients, Set::size).register(meterRegistry);
    }

    SseEmitter open(UUID eventId) {
        return open(eventId, new SseEmitter(properties.timeout().toMillis()));
    }

    SseEmitter open(UUID eventId, SseEmitter emitter) {
        Instant now = clock.instant();
        boolean over = isOver(catalogApi.saleWindow(eventId), now);
        SeatMapPayload map = seatMapService.getSeatMap(eventId);
        if (closing || !slots.tryAcquire()) {
            throw new ApiException(ErrorCode.BUSY);
        }
        SeatStreamClient client = new SeatStreamClient(eventId, emitter);
        emitter.onCompletion(() -> remove(client));
        emitter.onError(ex -> remove(client));
        client.send(over ? closed() : snapshot(map.etag()), over ? null : map.etag(), now, sender, this::remove);
        clients.add(client);
        lastMaps.putIfAbsent(eventId, map);
        if (closing) {
            remove(client);
            throw new ApiException(ErrorCode.BUSY);
        }
        return emitter;
    }

    @Scheduled(fixedDelayString = "${app.jobs.seat-stream.interval}")
    void scheduled() {
        runOnce(clock.instant());
    }

    void runOnce(Instant now) {
        if (closing) {
            return;
        }
        Map<UUID, List<SeatStreamClient>> watchers =
                clients.stream().collect(Collectors.groupingBy(SeatStreamClient::eventId));
        lastMaps.keySet().retainAll(watchers.keySet());
        watchers.forEach((eventId, eventClients) -> {
            try {
                publish(eventId, eventClients, now);
            } catch (RuntimeException ex) {
                jobFailed.increment();
                log.warn("SeatStreamService failed for event {}: {}", eventId, ex.getClass().getSimpleName());
            }
        });
    }

    @EventListener(ContextClosedEvent.class)
    void close() {
        closing = true;
        sender.shutdownNow();
        clients.forEach(client -> Thread.startVirtualThread(client::complete));
    }

    boolean idle() {
        return clients.stream().noneMatch(SeatStreamClient::sending);
    }

    int watchedEvents() {
        return lastMaps.size();
    }

    private void publish(UUID eventId, List<SeatStreamClient> eventClients, Instant now) {
        if (isOver(catalogApi.saleWindow(eventId), now)) {
            eventClients.forEach(client -> client.send(closed(), null, now, sender, this::remove));
            return;
        }
        SeatMapPayload map = seatMapService.getSeatMap(eventId);
        SeatMapPayload last = lastMaps.put(eventId, map);
        List<SeatChange> changed = last == null ? List.of() : changes(last, map);
        String seats = changed.isEmpty() || changed.size() > MAX_CHANGES
                ? null : jsonMapper.writeValueAsString(new SeatsData(map.etag(), changed));
        for (SeatStreamClient client : eventClients) {
            if (!map.etag().equals(client.etag())) {
                boolean upToDate = seats != null && last.etag().equals(client.etag());
                client.send(upToDate ? SseEmitter.event().name("seats").data(seats) : snapshot(map.etag()),
                        map.etag(), now, sender, this::remove);
            } else if (!now.isBefore(client.lastSentAt().plus(properties.pingInterval()))) {
                client.send(SseEmitter.event().comment(" ping"), map.etag(), now, sender, this::remove);
            }
        }
    }

    private void remove(SeatStreamClient client) {
        if (clients.remove(client)) {
            slots.release();
        }
    }

    private SseEventBuilder snapshot(String etag) {
        return SseEmitter.event().name("snapshot").data(jsonMapper.writeValueAsString(new SnapshotData(etag)));
    }

    private static SseEventBuilder closed() {
        return SseEmitter.event().name("closed").data("{}");
    }

    private static boolean isOver(SaleWindow window, Instant now) {
        return window.status() != EventStatus.PUBLISHED || !now.isBefore(window.salesCloseAt());
    }

    private static List<SeatChange> changes(SeatMapPayload last, SeatMapPayload map) {
        return map.availability().entrySet().stream()
                .filter(seat -> !seat.getValue().equals(last.availability().get(seat.getKey())))
                .map(seat -> new SeatChange(seat.getKey(), seat.getValue()))
                .toList();
    }

    private record SnapshotData(String etag) {}

    private record SeatChange(long id, boolean available) {}

    private record SeatsData(String etag, List<SeatChange> changed) {}
}
