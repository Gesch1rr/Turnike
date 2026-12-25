package com.bilet.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class SeatGateTest {

    @Test
    void INV_16_redis_hatasinda_kapi_atlanir_ve_metrik_artar() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        SeatGate gate = new SeatGate(redis, new GateProperties(true, Duration.ofSeconds(5)), metrics);

        when(redis.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));

        boolean acquired = gate.acquire(UUID.randomUUID(), List.of(1L), UUID.randomUUID());
        assertThat(acquired).isFalse();
        assertThat(metrics.counter("gate.bypassed").count()).isEqualTo(1.0);

        StringRedisTemplate disabledRedis = mock(StringRedisTemplate.class);
        SeatGate disabled = new SeatGate(disabledRedis, new GateProperties(false, Duration.ofSeconds(5)), metrics);
        assertThat(disabled.acquire(UUID.randomUUID(), List.of(1L), UUID.randomUUID())).isFalse();
        disabled.release(UUID.randomUUID(), List.of(1L), UUID.randomUUID());
        verifyNoInteractions(disabledRedis);
    }
}
