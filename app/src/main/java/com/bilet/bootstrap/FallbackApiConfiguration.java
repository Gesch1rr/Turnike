package com.bilet.bootstrap;

import com.bilet.catalog.api.CatalogApi;
import com.bilet.catalog.api.PublishGuard;
import com.bilet.identity.api.UserDirectory;
import com.bilet.inventory.api.InventoryApi;
import com.bilet.messaging.api.Outbox;
import com.bilet.messaging.api.ProcessedMessages;
import com.bilet.order.api.OrderPaymentApi;
import com.bilet.order.api.OrderQueryApi;
import com.bilet.ticketing.api.TicketingApi;
import java.lang.reflect.Proxy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;

@Configuration(proxyBeanMethods = false)
class FallbackApiConfiguration {

    @Bean
    @Fallback
    Outbox fallbackOutbox() {
        return unsupported(Outbox.class);
    }

    @Bean
    @Fallback
    ProcessedMessages fallbackProcessedMessages() {
        return unsupported(ProcessedMessages.class);
    }

    @Bean
    @Fallback
    UserDirectory fallbackUserDirectory() {
        return unsupported(UserDirectory.class);
    }

    @Bean
    @Fallback
    CatalogApi fallbackCatalogApi() {
        return unsupported(CatalogApi.class);
    }

    @Bean
    @Fallback
    PublishGuard fallbackPublishGuard() {
        return unsupported(PublishGuard.class);
    }

    @Bean
    @Fallback
    InventoryApi fallbackInventoryApi() {
        return unsupported(InventoryApi.class);
    }

    @Bean
    @Fallback
    TicketingApi fallbackTicketingApi() {
        return unsupported(TicketingApi.class);
    }

    @Bean
    @Fallback
    OrderPaymentApi fallbackOrderPaymentApi() {
        return unsupported(OrderPaymentApi.class);
    }

    @Bean
    @Fallback
    OrderQueryApi fallbackOrderQueryApi() {
        return unsupported(OrderQueryApi.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> T unsupported(Class<T> type) {
        return (T) Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "Fallback(" + type.getSimpleName() + ")";
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    }
                    throw new UnsupportedOperationException(type.getSimpleName() + "." + method.getName());
                });
    }
}
