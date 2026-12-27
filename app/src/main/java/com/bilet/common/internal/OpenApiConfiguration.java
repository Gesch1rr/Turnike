package com.bilet.common.internal;

import com.bilet.common.api.CurrentUser;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.AntPathMatcher;

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("springdoc.api-docs.enabled")
class OpenApiConfiguration {

    record ProblemDetail(
            URI type,
            String title,
            int status,
            String detail,
            URI instance,
            ErrorCode code,
            List<InvalidField> errors
    ) {}

    @Bean
    OpenAPI openApi() {
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(CurrentUser.class);
        return new OpenAPI()
                .info(new Info().title("Turnike").version("v1"))
                .components(new Components().addSecuritySchemes("jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));
    }

    @Bean
    OpenApiCustomizer errorsAndSecurity() {
        return api -> {
            ModelConverters.getInstance(true).readAll(ProblemDetail.class).forEach(api.getComponents()::addSchemas);
            api.getComponents().getSchemas().get("ProblemDetail").setRequired(List.of("code", "status", "title"));
            requireFields(api, new Schema<>().$ref("InvalidField"), true);
            ApiResponse error = new ApiResponse().description("Hata").content(new Content().addMediaType(
                    org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    new MediaType().schema(new Schema<>().$ref("ProblemDetail"))));
            api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
                operation.getResponses().values().forEach(response -> requireFields(api, response.getContent(), true));
                if (operation.getRequestBody() != null) {
                    requireFields(api, operation.getRequestBody().getContent(), false);
                }
                operation.getResponses().setDefault(error);
                if (!isPublic(method, path)) {
                    operation.addSecurityItem(new SecurityRequirement().addList("jwt"));
                }
            }));
        };
    }

    private static void requireFields(OpenAPI api, Content content, boolean nullableToo) {
        if (content != null) {
            content.values().forEach(media -> requireFields(api, media.getSchema(), nullableToo));
        }
    }

    private static void requireFields(OpenAPI api, Schema<?> schema, boolean nullableToo) {
        if (schema.getItems() != null) {
            requireFields(api, schema.getItems(), nullableToo);
        }
        if (schema.get$ref() == null) {
            return;
        }
        Schema<?> target = api.getComponents().getSchemas()
                .get(schema.get$ref().substring(Components.COMPONENTS_SCHEMAS_REF.length()));
        List<String> required = target.getProperties().entrySet().stream()
                .filter(field -> nullableToo || field.getValue().getTypes() == null
                        || !field.getValue().getTypes().contains("null"))
                .map(Map.Entry::getKey).sorted().toList();
        if (!required.equals(target.getRequired())) {
            target.setRequired(required);
            target.getProperties().values().forEach(field -> requireFields(api, field, nullableToo));
        }
    }

    private static boolean isPublic(PathItem.HttpMethod method, String path) {
        String[] patterns = switch (method) {
            case GET -> SecurityConfiguration.PUBLIC_GET;
            case POST -> SecurityConfiguration.PUBLIC_POST;
            default -> new String[0];
        };
        return Stream.of(patterns).anyMatch(pattern -> new AntPathMatcher().match(pattern, path));
    }
}
