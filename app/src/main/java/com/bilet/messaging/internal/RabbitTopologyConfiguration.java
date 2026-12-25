package com.bilet.messaging.internal;

import com.bilet.messaging.api.QueueNames;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.rabbitmq.autoconfigure.RabbitListenerRetrySettingsCustomizer;
import org.springframework.boot.rabbitmq.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class RabbitTopologyConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RabbitTopologyConfiguration.class);

    static final List<QueueBinding> BINDINGS = List.of(
            new QueueBinding(QueueNames.ORDER_EVENT_CANCELLED, "event.cancelled"),
            new QueueBinding(QueueNames.NOTIFICATION_ORDER_PAID, "order.paid"),
            new QueueBinding(QueueNames.PAYMENT_ORDER_CLOSED, "order.closed"),
            new QueueBinding(QueueNames.PAYMENT_REFUND_REQUESTED, "order.refund-requested"),
            new QueueBinding(QueueNames.NOTIFICATION_PAYMENT_REFUNDED, "payment.refunded"));

    record QueueBinding(String queue, String routingKey) {}

    @Bean
    Declarables messagingTopology() {
        TopicExchange exchange = new TopicExchange(QueueNames.EXCHANGE, true, false);
        List<Declarable> declarables = new ArrayList<>();
        declarables.add(exchange);
        for (QueueBinding entry : BINDINGS) {
            String dlqName = entry.queue() + QueueNames.DLQ_SUFFIX;
            Queue mainQueue = QueueBuilder.durable(entry.queue())
                    .quorum()
                    .deadLetterExchange("")
                    .deadLetterRoutingKey(dlqName)
                    .build();
            Queue dlq = QueueBuilder.durable(dlqName)
                    .quorum()
                    .build();
            declarables.add(mainQueue);
            declarables.add(dlq);
            declarables.add(BindingBuilder.bind(mainQueue).to(exchange).with(entry.routingKey()));
        }
        return new Declarables(declarables);
    }

    @Bean
    MessageConverter messageConverter(JsonMapper jsonMapper) {
        return new JacksonJsonMessageConverter(jsonMapper);
    }

    @Bean
    RabbitListenerRetrySettingsCustomizer nonRetryableConversionErrors() {
        return settings -> {
            settings.getExceptionExcludes().add(MessageConversionException.class);
            settings.getExceptionExcludes().add(org.springframework.messaging.converter.MessageConversionException.class);
            settings.getExceptionExcludes().add(AmqpRejectAndDontRequeueException.class);
        };
    }

    @Bean
    RabbitTemplateCustomizer returnedMessageLogger() {
        return template -> template.setReturnsCallback(returned -> log.warn(
                "Returned message exchange={} routingKey={} replyCode={} replyText={}",
                returned.getExchange(),
                returned.getRoutingKey(),
                returned.getReplyCode(),
                returned.getReplyText()));
    }
}
