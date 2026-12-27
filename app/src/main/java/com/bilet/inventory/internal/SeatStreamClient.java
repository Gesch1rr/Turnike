package com.bilet.inventory.internal;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder;

final class SeatStreamClient {

    private final UUID eventId;
    private final SseEmitter emitter;
    private final AtomicBoolean sending = new AtomicBoolean();
    private volatile String etag;
    private volatile Instant lastSentAt;

    SeatStreamClient(UUID eventId, SseEmitter emitter) {
        this.eventId = eventId;
        this.emitter = emitter;
    }

    UUID eventId() {
        return eventId;
    }

    String etag() {
        return etag;
    }

    boolean sending() {
        return sending.get();
    }

    Instant lastSentAt() {
        return lastSentAt;
    }

    void send(SseEventBuilder event, String newEtag, Instant now, Executor sender, Consumer<SeatStreamClient> onFailure) {
        if (!sending.compareAndSet(false, true)) {
            return;
        }
        etag = newEtag;
        lastSentAt = now;
        sender.execute(() -> {
            try {
                emitter.send(event);
                if (newEtag == null) {
                    emitter.complete();
                }
            } catch (IOException | RuntimeException ex) {
                onFailure.accept(this);
            } finally {
                sending.set(false);
            }
        });
    }

    void complete() {
        emitter.complete();
    }
}
