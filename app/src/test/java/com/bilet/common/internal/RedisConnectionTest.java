package com.bilet.common.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bilet.support.RaceRunner;
import io.lettuce.core.resource.ClientResources;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisConnectionTest {

    private static final int CALLERS = 40;
    private static final Duration CALL_LIMIT = Duration.ofSeconds(1);

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
            .withUserConfiguration(RedisConfiguration.class, RedisConnector.class, Properties.class)
            .withPropertyValues("spring.data.redis.host=127.0.0.1");

    @Test
    void AUTH_08_baglanti_kurulmadan_istek_alttaki_fabrikaya_gitmez() {
        RedisConnectionFactory delegate = mock(RedisConnectionFactory.class);
        RedisConnector connector = mock(RedisConnector.class);
        var factory = new NonBlockingRedisConnectionFactory(delegate, connector);

        when(connector.isConnected()).thenReturn(false);
        assertThatThrownBy(factory::getConnection).isInstanceOf(RedisConnectionFailureException.class);
        verifyNoInteractions(delegate);

        RedisConnection connection = mock(RedisConnection.class);
        when(connector.isConnected()).thenReturn(true);
        when(delegate.getConnection()).thenReturn(connection);
        assertThat(factory.getConnection()).isSameAs(connection);
        verify(delegate).getConnection();
    }

    @Test
    void AUTH_08_cevap_vermeyen_adreste_acilan_uygulamada_cagrilar_beklemez() throws IOException {
        try (ServerSocket silent = localSocket()) {
            app.withPropertyValues("spring.data.redis.port=" + silent.getLocalPort()).run(context -> {
                var metrics = new SimpleMeterRegistry();
                var limiter = new RedisRateLimiter(
                        context.getBean(StringRedisTemplate.class),
                        metrics,
                        new RateLimitProperties(true),
                        new LocalRateLimiter(Clock.fixed(Instant.parse("2027-06-01T12:00:00Z"), ZoneOffset.UTC)));

                Map<String, Integer> outcomes = RaceRunner.race(CALLERS, no -> {
                    long start = System.nanoTime();
                    limiter.check("kesinti:" + no, 1, Duration.ofMinutes(1));
                    return System.nanoTime() - start < CALL_LIMIT.toNanos() ? "zamaninda" : "gec";
                });

                assertThat(outcomes).isEqualTo(Map.of("zamaninda", CALLERS));
                assertThat(metrics.counter("ratelimit.fallback").count()).isEqualTo(CALLERS);
            });
        }
    }

    @Test
    void AUTH_08_uzun_kesintide_yeniden_baglanma_araligi_ayardaki_sureyi_asmaz() {
        app.withPropertyValues("spring.data.redis.port=1", "app.redis.reconnect-interval=2s").run(context -> {
            var delay = context.getBean(ClientResources.class).reconnectDelay();
            assertThat(delay.createDelay(1)).isLessThan(Duration.ofMillis(10));
            assertThat(delay.createDelay(100)).isEqualTo(Duration.ofSeconds(2));
        });
    }

    private static ServerSocket localSocket() throws IOException {
        return new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RedisReconnectProperties.class)
    static class Properties {
    }
}
