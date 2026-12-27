package com.bilet.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.inventory.InventoryIntegrationTest;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

@Tag("http")
@TestPropertySource(properties = "app.seat-stream.max-connections=3")
class SeatStreamHttpIT extends InventoryIntegrationTest {

    @Autowired
    private SeatStreamService seatStreamService;

    private final List<SseConnection> opened = new ArrayList<>();

    @AfterEach
    void closeOpenedStreams() {
        opened.forEach(SseConnection::close);
        opened.clear();
        if (metrics.gauge("seat.stream.connections") > 0.0) {
            Awaitility.await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(50)).until(() -> {
                tickAfter(Duration.ofSeconds(16));
                return metrics.gauge("seat.stream.connections") == 0.0;
            });
        }
    }

    @Test
    void INV_33_harita_acikken_koltuk_tutulur_ve_suresi_dolar_seats_olayi_gelir() throws Exception {
        var event = testData.standardEvent();
        String initialEtag = api.get("/events/" + event.id() + "/seats").header("ETag");
        var stream = connect(event.id());
        assertThat(stream.response.statusCode()).isEqualTo(200);
        assertThat(stream.header("content-type")).startsWith("text/event-stream");
        assertThat(stream.header("cache-control")).isEqualTo("no-cache");
        assertThat(stream.header("x-accel-buffering")).isEqualTo("no");

        SseFrame snap = stream.nextFrame();
        assertThat(snap.event()).isEqualTo("snapshot");
        assertThat(jsonMapper.readTree(snap.data()).get("etag").asString()).isEqualTo(initialEtag);
        long seatId = event.seatId(1);
        holdSeat(event.id(), testData.u1().id(), seatId);
        tickAfter(Duration.ofMillis(1001));
        assertThat(assertSeatsFrame(stream.nextFrame(), seatId, false).get("etag").asString()).isNotEqualTo(initialEtag);
        tickAfter(Duration.ofSeconds(15));
        assertThat(stream.nextFrame().comment()).isEqualTo(": ping");
        tickAfter(Duration.ofMinutes(10));
        assertSeatsFrame(stream.nextFrame(), seatId, true);
    }

    @Test
    void INV_34_akis_acikken_etkinlik_iptal_edilir_veya_satis_kapanir_closed_gelir() throws Exception {
        var event = testData.standardEvent();
        var admin = api.asAdmin(testData.admin("admin@test.local").id());
        var stream = connect(event.id());
        assertThat(stream.nextFrame().event()).isEqualTo("snapshot");

        assertThat(admin.post("/admin/events/" + event.id() + "/cancel", null).status()).isEqualTo(200);
        tickAfter(Duration.ofMillis(1001));
        assertThat(stream.nextFrame().event()).isEqualTo("closed");
        assertThat(stream.nextFrame()).isNull();
        Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> metrics.gauge("seat.stream.connections") == 0.0);
        jobs.run("SeatStreamService");
        assertThat(seatStreamService.watchedEvents()).isZero();

        Instant now = clock.instant();
        var upcoming = testData.createEvent("Gelecek", "Salon", now.plus(Duration.ofDays(2)),
                now.plus(Duration.ofHours(1)), now.plus(Duration.ofHours(2)), 6, "PUBLISHED", 4);
        var preSale = connect(upcoming.id());
        assertThat(preSale.nextFrame().event()).isEqualTo("snapshot");
        tickAfter(Duration.ofSeconds(15));
        assertThat(preSale.nextFrame().comment()).isEqualTo(": ping");
        clock.set(upcoming.salesCloseAt());
        jobs.run("SeatStreamService");
        assertThat(preSale.nextFrame().event()).isEqualTo("closed");
        assertThat(preSale.nextFrame()).isNull();
    }

    @Test
    void INV_35_baglanti_siniri_dolunca_503_busy_kopan_istemci_yer_acar() throws Exception {
        var event = testData.standardEvent();
        var c1 = connect(event.id());
        var c2 = connect(event.id());
        var c3 = connect(event.id());
        for (SseConnection c : List.of(c1, c2, c3)) assertThat(c.nextFrame().event()).isEqualTo("snapshot");
        assertThat(metrics.gauge("seat.stream.connections")).isEqualTo(3.0);

        var busy = rawGet(event.id());
        assertThat(busy.statusCode()).isEqualTo(503);
        assertThat(busy.headers().firstValue("content-type").orElse("")).startsWith("application/problem+json");
        assertThat(busy.headers().firstValue("retry-after").orElse("")).isEqualTo("1");
        assertThat(jsonMapper.readTree(busy.body()).get("code").asString()).isEqualTo("BUSY");

        c1.close();
        Awaitility.await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(50)).until(() -> {
            tickAfter(Duration.ofSeconds(16));
            return metrics.gauge("seat.stream.connections") == 2.0;
        });
        assertThat(logs.errors()).isEmpty();

        var c4 = connect(event.id());
        assertThat(c4.response.statusCode()).isEqualTo(200);
        assertThat(c4.nextFrame().event()).isEqualTo("snapshot");
        assertThat(metrics.gauge("seat.stream.connections")).isEqualTo(3.0);
    }

    @Test
    void INV_36_yavas_istemci_digerlerini_ve_yayini_durdurmaz() throws Exception {
        var event = testData.standardEvent();
        var fast = connect(event.id());
        assertThat(fast.nextFrame().event()).isEqualTo("snapshot");
        BlockingEmitter slow = new BlockingEmitter();
        seatStreamService.open(event.id(), slow);

        holdSeat(event.id(), testData.u1().id(), event.seatId(1));
        tickAfter(Duration.ofMillis(1001));
        assertThat(slow.enteredBlockedSend.await(3, TimeUnit.SECONDS)).isTrue();
        assertSeatsFrame(fast.nextFrame(), event.seatId(1), false);

        holdSeat(event.id(), testData.u2().id(), event.seatId(2));
        clock.advance(Duration.ofMillis(1001));
        jobs.run("SeatStreamService");
        String latestEtag = assertSeatsFrame(fast.nextFrame(), event.seatId(2), false).get("etag").asString();
        assertThat(slow.sendCalls.get()).isEqualTo(2);

        slow.unblockSend.countDown();
        assertThat(slow.exitedBlockedSend.await(3, TimeUnit.SECONDS)).isTrue();
        Awaitility.await().atMost(Duration.ofSeconds(3)).pollInterval(Duration.ofMillis(20)).until(() -> {
            jobs.run("SeatStreamService");
            return slow.frames.size() >= 3;
        });
        assertThat(slow.frames.get(2)).contains("event:snapshot").contains(jsonMapper.writeValueAsString(latestEtag));
        slow.complete();
    }

    @Test
    void draft_ve_bilinmeyen_etkinlik_404_doner() throws Exception {
        var draft = testData.draftEvent(4);
        for (UUID id : List.of(draft.id(), UUID.randomUUID())) {
            var res = rawGet(id);
            assertThat(res.statusCode()).isEqualTo(404);
            assertThat(res.headers().firstValue("content-type").orElse("")).startsWith("application/problem+json");
            assertThat(jsonMapper.readTree(res.body()).get("code").asString()).isEqualTo("NOT_FOUND");
        }
        assertThat(metrics.gauge("seat.stream.connections")).isZero();
    }

    private void holdSeat(UUID eventId, UUID userId, long seatId) {
        assertThat(api.asUser(userId).post("/events/" + eventId + "/holds", holdBody(List.of(seatId))).status()).isEqualTo(201);
    }
    private void tickAfter(Duration delta) {
        Awaitility.await().atMost(Duration.ofSeconds(3)).pollInterval(Duration.ofMillis(5)).until(seatStreamService::idle);
        clock.advance(delta);
        jobs.run("SeatStreamService");
    }

    private JsonNode assertSeatsFrame(SseFrame frame, long seatId, boolean available) {
        assertThat(frame.event()).isEqualTo("seats");
        JsonNode json = jsonMapper.readTree(frame.data());
        assertThat(json.get("changed")).hasSize(1);
        assertThat(json.get("changed").get(0).get("id").asLong()).isEqualTo(seatId);
        assertThat(json.get("changed").get(0).get("available").asBoolean()).isEqualTo(available);
        return json;
    }

    private SseConnection connect(UUID eventId) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        SseConnection conn = new SseConnection(client, client.send(streamRequest(eventId), HttpResponse.BodyHandlers.ofInputStream()));
        opened.add(conn);
        return conn;
    }
    private HttpResponse<String> rawGet(UUID eventId) throws Exception {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            return client.send(streamRequest(eventId), HttpResponse.BodyHandlers.ofString());
        }
    }
    private HttpRequest streamRequest(UUID eventId) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/events/" + eventId + "/seats/stream"))
                .header("Accept", "text/event-stream").GET().build();
    }

    private record SseFrame(String event, String data, String comment) {}

    private static final class SseConnection implements AutoCloseable {
        final HttpResponse<InputStream> response;
        private final HttpClient client;
        private final BufferedReader reader;

        SseConnection(HttpClient client, HttpResponse<InputStream> response) {
            this.client = client;
            this.response = response;
            this.reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        }

        String header(String name) { return response.headers().firstValue(name).orElse(""); }
        SseFrame nextFrame() throws Exception { return CompletableFuture.supplyAsync(this::readFrame).get(3, TimeUnit.SECONDS); }

        private SseFrame readFrame() {
            try {
                String event = null, comment = null;
                StringBuilder data = new StringBuilder();
                for (String line; (line = reader.readLine()) != null; ) {
                    if (line.isEmpty() && (event != null || !data.isEmpty() || comment != null)) {
                        return new SseFrame(event, data.toString(), comment);
                    } else if (line.startsWith(":")) comment = line;
                    else if (line.startsWith("event:")) event = line.substring(6).trim();
                    else if (line.startsWith("data:")) data.append(data.isEmpty() ? "" : "\n").append(line.substring(5).trim());
                }
                return null;
            } catch (IOException ex) { throw new RuntimeException(ex); }
        }

        @Override public void close() { try { reader.close(); } catch (IOException ignored) {} client.shutdownNow(); }
    }

    private static final class BlockingEmitter extends SseEmitter {
        final CountDownLatch enteredBlockedSend = new CountDownLatch(1), unblockSend = new CountDownLatch(1),
                exitedBlockedSend = new CountDownLatch(1);
        final AtomicInteger sendCalls = new AtomicInteger();
        final List<String> frames = new CopyOnWriteArrayList<>();
        private Runnable completionCallback;

        @Override public void onCompletion(Runnable callback) { this.completionCallback = callback; }
        @Override public void complete() { if (completionCallback != null) completionCallback.run(); }

        @Override public void send(SseEventBuilder builder) {
            int call = sendCalls.incrementAndGet();
            StringBuilder raw = new StringBuilder();
            builder.build().forEach(part -> raw.append(part.getData()));
            if (call == 2) {
                enteredBlockedSend.countDown();
                try { unblockSend.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                finally { frames.add(raw.toString()); exitedBlockedSend.countDown(); }
                return;
            }
            frames.add(raw.toString());
        }
    }
}
