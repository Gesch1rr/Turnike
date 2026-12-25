package com.bilet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.rabbitmq.autoconfigure.RabbitProperties;
import org.springframework.boot.retry.RetryPolicySettings;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.backoff.BackOffExecution;

class MessagingTest {

    @Test
    void MSG_07b_normal_tekrar_araliklari() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties props = yaml.getObject();
        assertThat(props).isNotNull();

        RabbitProperties rabbitProperties = new Binder(new MapConfigurationPropertySource(props))
                .bind("spring.rabbitmq", RabbitProperties.class)
                .get();
        RabbitProperties.ListenerRetry retry = rabbitProperties.getListener().getSimple().getRetry();

        assertThat(retry.isEnabled()).isTrue();
        assertThat(retry.getMaxRetries()).isEqualTo(3L);
        assertThat(retry.getInitialInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(retry.getMultiplier()).isEqualTo(5.0);
        assertThat(retry.getMaxInterval()).isEqualTo(Duration.ofSeconds(15));

        RetryPolicySettings settings = new RetryPolicySettings();
        settings.setMaxRetries(retry.getMaxRetries());
        settings.setDelay(retry.getInitialInterval());
        settings.setMultiplier(retry.getMultiplier());
        settings.setMaxDelay(retry.getMaxInterval());
        BackOffExecution backOff = settings.createRetryPolicy().getBackOff().start();
        assertThat(backOff.nextBackOff()).isEqualTo(1_000L);
        assertThat(backOff.nextBackOff()).isEqualTo(5_000L);
        assertThat(backOff.nextBackOff()).isEqualTo(15_000L);
        assertThat(backOff.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }
}
