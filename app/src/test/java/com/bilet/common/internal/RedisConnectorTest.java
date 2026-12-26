package com.bilet.common.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;

class RedisConnectorTest {

    @Test
    void AUTH_08_kapanista_kesme_yutulsa_bile_arka_plan_denemesi_durur() throws Exception {
        var inRetry = new CountDownLatch(1);
        var retryFinished = new CountDownLatch(1);
        var calls = new AtomicInteger();

        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        when(factory.getConnection()).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 2) {
                inRetry.countDown();
                try {
                    Thread.sleep(Duration.ofSeconds(5));
                } catch (InterruptedException ignored) {
                } finally {
                    retryFinished.countDown();
                }
            }
            throw new RedisConnectionFailureException("down");
        });

        var connector = new RedisConnector(factory, new RedisReconnectProperties(Duration.ofMillis(10)));
        try {
            assertThat(inRetry.await(2, TimeUnit.SECONDS)).isTrue();
            connector.destroy();
            assertThat(retryFinished.await(2, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);
            assertThat(calls.get()).isEqualTo(2);
        } finally {
            connector.destroy();
        }
    }
}
