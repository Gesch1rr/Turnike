package com.bilet.common.internal;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.resource.Delay;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.data.redis.autoconfigure.ClientResourcesBuilderCustomizer;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration(proxyBeanMethods = false)
class RedisConfiguration {

    @Bean
    LettuceClientOptionsBuilderCustomizer lettuceClientOptionsBuilderCustomizer() {
        return builder -> builder.disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
    }

    @Bean
    ClientResourcesBuilderCustomizer redisReconnectDelayCustomizer(RedisReconnectProperties properties) {
        return builder -> builder.reconnectDelay(
                Delay.exponential(Duration.ZERO, properties.reconnectInterval(), 2, TimeUnit.MILLISECONDS));
    }

    @Bean
    StringRedisTemplate stringRedisTemplate(RedisConnectionFactory connectionFactory, RedisConnector connector) {
        return new StringRedisTemplate(new NonBlockingRedisConnectionFactory(connectionFactory, connector));
    }
}
