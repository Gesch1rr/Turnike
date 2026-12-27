package com.bilet.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.ApiClient.ApiResponse;
import com.bilet.support.IntegrationTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@Tag("http")
@TestPropertySource(properties = "app.cors.allowed-origins=http://localhost:5173")
class CorsHttpIT extends IntegrationTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Test
    void GEN_15a_yalniz_izinli_kok_cors_basligi_alir() {
        var allowed = preflight("http://localhost:5173", "/orders");
        assertThat(allowed.status()).isEqualTo(200);
        assertThat(allowed.header("Access-Control-Allow-Origin")).isEqualTo("http://localhost:5173");
        assertThat(allowed.header("Access-Control-Allow-Credentials")).isEqualTo("true");
        assertThat(allowed.header("Access-Control-Allow-Methods")).isEqualTo("GET,POST,PUT,DELETE,OPTIONS");
        assertThat(allowed.header("Access-Control-Allow-Headers")).isEqualTo("authorization, idempotency-key");
        assertThat(allowed.header("Access-Control-Max-Age")).isEqualTo("3600");

        var read = api.withHeader("Origin", "http://localhost:5173").get("/events");
        assertThat(read.status()).isEqualTo(200);
        assertThat(read.header("Access-Control-Expose-Headers")).isEqualTo("ETag, Retry-After");

        assertThat(preflight("http://kotu.example", "/orders").header("Access-Control-Allow-Origin")).isNull();
        assertThat(preflight("http://localhost:5173", "/psp/webhooks").header("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    void GEN_17a_ayri_kokten_etkinlik_guncellemeye_on_istek_izin_verir() {
        String path = "/admin/events/" + UUID.randomUUID();
        var allowed = preflight("http://localhost:5173", "PUT", path);
        assertThat(allowed.status()).isEqualTo(200);
        assertThat(allowed.header("Access-Control-Allow-Methods").split(",")).contains("PUT");

        var denied = preflight("http://kotu.example", "PUT", path);
        assertThat(denied.header("Access-Control-Allow-Origin")).isNull();
        assertThat(denied.header("Access-Control-Allow-Methods")).isNull();
    }

    @Test
    void GEN_17b_butun_uclarin_yontemleri_cors_listesinde() {
        var allowed = List.of(preflight("http://localhost:5173", "GET", "/events")
                .header("Access-Control-Allow-Methods").split(","));
        var endpoints = mappings.getHandlerMethods().keySet().stream()
                .filter(info -> !info.getPatternValues().contains("/api/v1/psp/webhooks"))
                .toList();

        assertThat(endpoints).isNotEmpty().allSatisfy(info -> assertThat(allowed).as(info.toString())
                .containsAll(info.getMethodsCondition().getMethods().stream().map(Enum::name).toList()));
    }

    private ApiResponse preflight(String origin, String path) {
        return preflight(origin, "POST", path);
    }

    private ApiResponse preflight(String origin, String method, String path) {
        return api.withHeader("Origin", origin)
                .withHeader("Access-Control-Request-Method", method)
                .withHeader("Access-Control-Request-Headers", "authorization, idempotency-key")
                .send("OPTIONS", path, null);
    }
}
