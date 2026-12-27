package com.bilet.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.support.IntegrationTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Tag("http")
@TestPropertySource(properties = {"springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true"})
class OpenApiIT extends IntegrationTest {

    private static final Path COPY = Path.of("../docs/openapi.json");

    @Test
    void sema_depodaki_kopyayla_ayni() throws IOException {
        String root = "http://127.0.0.1:" + port;
        assertThat(api.get(root + "/swagger-ui/index.html").status()).isEqualTo(200);
        var response = api.get(root + "/v3/api-docs");
        assertThat(response.status()).isEqualTo(200);

        Map<?, ?> schema = response.as(Map.class);
        schema.remove("servers");
        String current = JsonMapper.builder()
                .enable(SerializationFeature.INDENT_OUTPUT, SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .build().writeValueAsString(schema).replace("\r\n", "\n") + "\n";

        if (Boolean.getBoolean("openapi.yaz")) {
            Files.writeString(COPY, current);
        }
        assertThat(COPY).exists();
        assertThat(Files.readString(COPY))
                .as("Şema değişti. Güncellemek için: "
                        + "./mvnw -pl app verify -Dit.test=OpenApiIT -Dopenapi.yaz=true")
                .isEqualToNormalizingNewlines(current);
    }
}
