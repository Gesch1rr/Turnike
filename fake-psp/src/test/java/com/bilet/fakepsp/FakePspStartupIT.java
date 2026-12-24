package com.bilet.fakepsp;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;

class FakePspStartupIT {

    @Test
    void missing_webhook_secret_prevents_startup() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(FakePspApplication.class)
                        .run("--server.port=0"))
                .rootCause()
                .hasMessageContaining("webhookSecret");
    }
}
