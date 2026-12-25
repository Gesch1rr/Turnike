package com.bilet.inventory.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
class SeatGate {

    private static final Logger log = LoggerFactory.getLogger(SeatGate.class);

    private static final DefaultRedisScript<Long> ACQUIRE_SCRIPT = new DefaultRedisScript<>(
            """
            for i = 1, #KEYS do
              local owner = redis.call('GET', KEYS[i])
              if owner and owner ~= ARGV[1] then return 0 end
            end
            for i = 1, #KEYS do
              redis.call('SET', KEYS[i], ARGV[1], 'PX', ARGV[2])
            end
            return 1
            """,
            Long.class
    );

    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            """
            for i = 1, #KEYS do
              if redis.call('GET', KEYS[i]) == ARGV[1] then
                redis.call('DEL', KEYS[i])
              end
            end
            return 1
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final GateProperties properties;
    private final Counter bypassed;

    SeatGate(StringRedisTemplate redisTemplate, GateProperties properties, MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.bypassed = meterRegistry.counter("gate.bypassed");
    }

    boolean acquire(UUID eventId, List<Long> seatIds, UUID userId) {
        if (!properties.enabled() || seatIds.isEmpty()) {
            return false;
        }
        List<String> keys = keysFor(eventId, seatIds);
        String ttlMs = Long.toString(Math.max(1L, properties.ttl().toMillis()));
        Long result;
        try {
            result = redisTemplate.execute(ACQUIRE_SCRIPT, keys, userId.toString(), ttlMs);
        } catch (RuntimeException ex) {
            bypassed.increment();
            log.warn("Seat gate bypassed: {}", ex.getClass().getSimpleName());
            return false;
        }
        if (result == null || result == 0L) {
            throw new ApiException(ErrorCode.SEAT_CONTENDED);
        }
        return true;
    }

    void release(UUID eventId, List<Long> seatIds, UUID userId) {
        if (!properties.enabled() || seatIds.isEmpty()) {
            return;
        }
        List<String> keys = keysFor(eventId, seatIds);
        try {
            redisTemplate.execute(RELEASE_SCRIPT, keys, userId.toString());
        } catch (RuntimeException ex) {
            log.warn("Seat gate release failed: {}", ex.getClass().getSimpleName());
        }
    }

    static List<String> keysFor(UUID eventId, List<Long> seatIds) {
        String prefix = "gate:{" + eventId + "}:";
        return seatIds.stream().map(id -> prefix + id).toList();
    }
}
