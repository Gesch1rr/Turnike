package com.bilet.inventory;

import java.util.Map;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = InventoryGateIntegrationTest.EnableGateInitializer.class)
public abstract class InventoryGateIntegrationTest extends InventoryIntegrationTest {

    static class EnableGateInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            context.addBeanFactoryPostProcessor(beanFactory ->
                    context.getEnvironment().getPropertySources().addFirst(
                            new MapPropertySource("inventoryGateOverride", Map.of("app.gate.enabled", "true"))));
        }
    }
}
