package com.bilet.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import com.bilet.support.IntegrationTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@Tag("http")
@TestPropertySource(properties = "app.cors.allowed-origins=http://localhost:5173")
class CorsHttpIT extends IntegrationTest {

    @Test
    void GEN_15a_yalniz_izinli_kok_cors_basligi_alir() {
        var allowed = preflight("http://localhost:5173", "/orders");
        assertThat(allowed.status()).isEqualTo(200);
        assertThat(allowed.header("Access-Control-Allow-Origin")).isEqualTo("http://localhost:5173");
        assertThat(allowed.header("Access-Control-Allow-Credentials")).isEqualTo("true");
        assertThat(allowed.header("Access-Control-Allow-Methods")).isEqualTo("GET,POST,DELETE,OPTIONS");
        assertThat(allowed.header("Access-Control-Allow-Headers")).isEqualTo("authorization, idempotency-key");
        assertThat(allowed.header("Access-Control-Max-Age")).isEqualTo("3600");

        var read = api.withHeader("Origin", "http://localhost:5173").get("/events");
        assertThat(read.status()).isEqualTo(200);
        assertThat(read.header("Access-Control-Expose-Headers")).isEqualTo("ETag, Retry-After");

        assertThat(preflight("http://kotu.example", "/orders").header("Access-Control-Allow-Origin")).isNull();
        assertThat(preflight("http://localhost:5173", "/psp/webhooks").header("Access-Control-Allow-Origin")).isNull();
    }

    private ApiResponse preflight(String origin, String path) {
        return api.withHeader("Origin", origin)
                .withHeader("Access-Control-Request-Method", "POST")
                .withHeader("Access-Control-Request-Headers", "authorization, idempotency-key")
                .send("OPTIONS", path, null);
    }
}
