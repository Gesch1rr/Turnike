package com.bilet.support;

import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import javax.sql.DataSource;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

@TestConfiguration(proxyBeanMethods = false)
public class TestSupportConfig {

    @Bean(destroyMethod = "")
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return TestContainers.POSTGRES;
    }

    @Bean(destroyMethod = "")
    @ServiceConnection
    RabbitMQContainer rabbitContainer() {
        return TestContainers.RABBIT;
    }

    @Bean(destroyMethod = "")
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return TestContainers.REDIS;
    }

    @Bean
    SqlCounter sqlCounter() {
        return new SqlCounter();
    }

    @Bean
    static BeanPostProcessor sqlCounterDataSourcePostProcessor(ObjectProvider<SqlCounter> sqlCounterProvider) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (bean instanceof DataSource ds) {
                    return sqlCounterProvider.getObject().wrap(ds);
                }
                return bean;
            }
        };
    }

    @Bean
    @Primary
    MutableClock mutableClock(ObjectProvider<StringRedisTemplate> redisProvider) {
        Runnable clearRedis = () -> {
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis == null) {
                return;
            }
            try {
                redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) conn -> {
                    conn.serverCommands().flushDb();
                    return null;
                });
            } catch (Exception ignored) {
            }
        };
        return new MutableClock(Instant.ofEpochSecond(1_800_000_000L), clearRedis);
    }

    @Bean
    @Primary
    Ticker mutableClockTicker(MutableClock clock) {
        return clock.ticker();
    }

    @Bean
    FilterRegistrationBean<ClockDriftFilter> clockDriftFilter(MutableClock clock) {
        var registration = new FilterRegistrationBean<>(new ClockDriftFilter(clock));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean(destroyMethod = "")
    ScriptedPsp scriptedPsp() {
        return TestContainers.PSP;
    }

    @Bean(destroyMethod = "")
    MailStub mailStub() {
        return TestContainers.MAIL;
    }

    @Bean
    TestData testData(JdbcClient jdbc, JdbcTemplate jdbcTemplate, MutableClock clock, ScriptedPsp psp) {
        return new TestData(jdbc, jdbcTemplate, clock, psp);
    }

    @Bean
    JobRunner jobRunner(ApplicationContext context, MutableClock clock) {
        return new JobRunner(context, clock);
    }

    @Bean
    Messages messages(
            RabbitTemplate rabbitTemplate,
            AmqpAdmin amqpAdmin,
            JobRunner jobRunner,
            MutableClock clock,
            JsonMapper jsonMapper) {
        return new Messages(
                rabbitTemplate,
                amqpAdmin,
                jobRunner,
                clock,
                jsonMapper,
                TestContainers.RABBIT.getHttpUrl(),
                TestContainers.RABBIT.getAdminUsername(),
                TestContainers.RABBIT.getAdminPassword());
    }

    @Bean
    FaultTrigger faultTrigger(JdbcTemplate jdbcTemplate) {
        return new FaultTrigger(jdbcTemplate);
    }

    @Bean
    Metrics metrics(MeterRegistry meterRegistry) {
        return new Metrics(meterRegistry);
    }

    @Bean
    Logs logs() {
        return new Logs();
    }
}
