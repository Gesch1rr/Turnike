package com.bilet.common.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ProblemResponsesTest {
    private final ApiExceptionHandler handler = new ApiExceptionHandler();
    private final JsonMapper mapper = JsonMapper.builder()
            .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
            .build();

    @Test
    void GEN_08_api_exception_problem_json_ve_ek_alanlar() {
        UUID holdId = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/events/1/holds");
        ApiException ex = new ApiException(ErrorCode.ACTIVE_HOLD_EXISTS, Map.of("holdId", holdId.toString()));

        ResponseEntity<ProblemDetail> response = handler.handleApiException(ex, request);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(response.getBody()));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
        assertThat(json.get("status").asInt()).isEqualTo(409);
        assertThat(json.get("code").asString()).isEqualTo("ACTIVE_HOLD_EXISTS");
        assertThat(json.get("holdId").asString()).isEqualTo(holdId.toString());
        assertThat(json.get("instance").asString()).isEqualTo("/api/v1/events/1/holds");
    }

    @Test
    void GEN_08_retry_after_varsayilan_ve_verilen_sure() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/test");

        for (ErrorCode code : List.of(ErrorCode.SEAT_CONTENDED, ErrorCode.RATE_LIMITED,
                ErrorCode.BUSY, ErrorCode.PAYMENT_UNAVAILABLE)) {
            ResponseEntity<ProblemDetail> response = handler.handleApiException(new ApiException(code), request);
            assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        }

        ResponseEntity<ProblemDetail> rounded = handler.handleApiException(
                new ApiException(ErrorCode.RATE_LIMITED, Duration.ofMillis(1_001)), request);
        assertThat(rounded.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");

        ResponseEntity<ProblemDetail> zero = handler.handleApiException(
                new ApiException(ErrorCode.RATE_LIMITED, Duration.ZERO), request);
        assertThat(zero.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
    }

    @Test
    void GEN_08_bozuk_json_yanlis_tip_ve_liste_elemani_hatalari() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/test/echo");
        String validId = UUID.randomUUID().toString();

        ResponseEntity<ProblemDetail> malformed = handleJacksonFailure(
                "{\"id\": \"" + validId + "\", \"password\": \"gizli-deger-123\"",
                request
        );
        String malformedJson = mapper.writeValueAsString(malformed.getBody());
        assertThat(malformed.getStatusCode().value()).isEqualTo(400);
        assertThat(malformedJson).doesNotContain("gizli-deger-123");
        assertThat(errorsOf(malformed)).extracting(InvalidField::field).containsExactly("body");

        ResponseEntity<ProblemDetail> badUuid = handleJacksonFailure("{\"id\": \"abc\"}", request);
        String badUuidJson = mapper.writeValueAsString(badUuid.getBody());
        assertThat(badUuidJson).doesNotContain("abc");
        assertThat(errorsOf(badUuid)).extracting(InvalidField::field).containsExactly("id");

        ResponseEntity<ProblemDetail> badElement = handleJacksonFailure(
                "{\"id\": \"" + validId + "\", \"seatIds\": [\"x\"]}",
                request
        );
        assertThat(errorsOf(badElement)).singleElement().satisfies(err -> {
            assertThat(err.field()).startsWith("seatIds");
            assertThat(err.message()).doesNotContain("x");
        });

        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new EchoPayload(null, null, null), "echo");
        binding.addError(new FieldError("echo", "id", null, false, null, null, "must not be null"));
        binding.addError(new FieldError("echo", "seatIds[0]", null, false, null, null, "must not be null"));
        Method sampleMethod = ProblemResponsesTest.class.getDeclaredMethod("sampleEndpoint", EchoPayload.class);
        MethodParameter param = new MethodParameter(sampleMethod, 0);
        ResponseEntity<ProblemDetail> validation = handler.handleMethodArgumentNotValid(
                new MethodArgumentNotValidException(param, binding),
                request
        );
        assertThat(validation.getStatusCode().value()).isEqualTo(400);
        assertThat(errorsOf(validation)).extracting(InvalidField::field).containsExactly("id", "seatIds[0]");

        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException(
                "gizli-param", UUID.class, "eventId", param, new IllegalArgumentException("bad uuid"));
        ResponseEntity<ProblemDetail> mismatchResp = handler.handleTypeMismatch(mismatch, request);
        assertThat(mapper.writeValueAsString(mismatchResp.getBody())).doesNotContain("gizli-param");
        assertThat(errorsOf(mismatchResp)).extracting(InvalidField::field).containsExactly("eventId");

        ResponseEntity<ProblemDetail> missingParam = handler.handleMissingParam(
                new MissingServletRequestParameterException("limit", "int"), request);
        assertThat(errorsOf(missingParam)).extracting(InvalidField::field).containsExactly("limit");

        ResponseEntity<ProblemDetail> missingHeader = handler.handleMissingHeader(
                new MissingRequestHeaderException("Idempotency-Key", param), request);
        assertThat(errorsOf(missingHeader)).extracting(InvalidField::field).containsExactly("Idempotency-Key");
    }

    @Test
    void GEN_05_veritabani_ve_havuz_hatalari_503_busy() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/test/db");
        List<Exception> busyErrors = List.of(
                new CannotGetJdbcConnectionException(
                        "HikariPool-1 - Connection is not available",
                        new SQLTransientConnectionException("timeout")
                ),
                new UncategorizedSQLException("q", "SELECT 1", new SQLException("canceled", "57014")),
                new UncategorizedSQLException("l", "SELECT 1", new SQLException("deadlock", "40P01")),
                new UncategorizedSQLException("l", "SELECT 1", new SQLException("lock", "55P03")),
                new UncategorizedSQLException("c", "SELECT 1", new SQLException("conn down", "08006"))
        );

        for (Exception ex : busyErrors) {
            ResponseEntity<ProblemDetail> response = handler.handleUnhandled(ex, request);
            String body = mapper.writeValueAsString(response.getBody());
            JsonNode json = mapper.readTree(body);

            assertThat(response.getStatusCode().value()).isEqualTo(503);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
            assertThat(json.get("code").asString()).isEqualTo("BUSY");
            assertThat(body).doesNotContain("SELECT 1", "HikariPool", "SQLException");
        }
    }

    @Test
    void GEN_08_bilinmeyen_yol_404_ve_bilinmeyen_hata_500() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/nonexistent");
        ResponseEntity<ProblemDetail> notFound = handler.handleNotFound(
                new NoResourceFoundException(HttpMethod.GET, "/api/v1/nonexistent", "/api/v1/nonexistent"), request);
        JsonNode notFoundJson = mapper.readTree(mapper.writeValueAsString(notFound.getBody()));
        assertThat(notFound.getStatusCode().value()).isEqualTo(404);
        assertThat(notFoundJson.get("code").asString()).isEqualTo("NOT_FOUND");

        ResponseEntity<ProblemDetail> serverError = handler.handleUnhandled(
                new RuntimeException("internal-db-secret-detail"), request);
        String body = mapper.writeValueAsString(serverError.getBody());
        JsonNode serverJson = mapper.readTree(body);
        assertThat(serverError.getStatusCode().value()).isEqualTo(500);
        assertThat(serverError.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(serverJson.get("code").asString()).isEqualTo("INTERNAL_ERROR");
        assertThat(body).doesNotContain("internal-db-secret-detail", "RuntimeException");
    }

    @Test
    void AUTH_06_security_401_ve_403_problem_json() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/events");
        MockHttpServletResponse unauth = new MockHttpServletResponse();
        ProblemResponses.writeError(request, unauth, mapper, ErrorCode.UNAUTHENTICATED);

        assertThat(unauth.getStatus()).isEqualTo(401);
        assertThat(unauth.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        JsonNode unauthJson = mapper.readTree(unauth.getContentAsString());
        assertThat(unauthJson.get("status").asInt()).isEqualTo(401);
        assertThat(unauthJson.get("code").asString()).isEqualTo("UNAUTHENTICATED");
        assertThat(unauthJson.get("instance").asString()).isEqualTo("/api/v1/admin/events");

        MockHttpServletResponse forbidden = new MockHttpServletResponse();
        ProblemResponses.writeError(request, forbidden, mapper, ErrorCode.FORBIDDEN);
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(forbidden.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        JsonNode forbiddenJson = mapper.readTree(forbidden.getContentAsString());
        assertThat(forbiddenJson.get("code").asString()).isEqualTo("FORBIDDEN");
    }

    private ResponseEntity<ProblemDetail> handleJacksonFailure(String rawJson, MockHttpServletRequest request) {
        JacksonException[] caught = new JacksonException[1];
        assertThatThrownBy(() -> {
            try {
                mapper.readValue(rawJson, EchoPayload.class);
            } catch (JacksonException ex) {
                caught[0] = ex;
                throw ex;
            }
        }).isInstanceOf(JacksonException.class);
        HttpMessageNotReadableException wrapped = new HttpMessageNotReadableException(
                "read error",
                caught[0],
                new MockHttpInputMessage(rawJson.getBytes())
        );
        return handler.handleMessageNotReadable(wrapped, request);
    }

    @SuppressWarnings("unchecked")
    private static List<InvalidField> errorsOf(ResponseEntity<ProblemDetail> response) {
        assertThat(response.getBody()).isNotNull();
        return (List<InvalidField>) response.getBody().getProperties().get("errors");
    }

    void sampleEndpoint(EchoPayload payload) {}

    record EchoPayload(UUID id, List<Long> seatIds, String password) {}
}
